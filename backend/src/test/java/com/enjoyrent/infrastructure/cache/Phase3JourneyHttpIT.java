package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.catalog.cache.PropertyPublicLoader;
import com.enjoyrent.promotion.ranking.HomeRankRebuilder;
import com.enjoyrent.promotion.ranking.PostIdBloom;
import com.enjoyrent.support.notice.BookingNoticeInbox;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 验证同一笔推广预约在多个节点和消息订阅之间的归属。串联身份、产权、单元、帖子、推广来源、预约、账本与收件箱记录，核对下架前后的业务状态。 */
class Phase3JourneyHttpIT {
    @TempDir Path temp;
    static final String PREFIX=ROOT+"journey:";
    static IsolatedPropertyTopic posts, timers, notices;
    /** 启用演示付款和两级缓存，默认暂停帖子过滤器与预约通知订阅，以便观察消息积压和恢复。 */
    @ActiveProfiles("demo")
    @TestPropertySource(properties={"phase1.group=journey","app.phase3.enabled=true","app.phase3.rank.maintenance-enabled=false",
            "app.phase3.posts.bloom-maintenance-enabled=false","app.phase3.posts.bloom-consumer-enabled=false",
            "app.phase3.social.notifications.enabled=false","app.phase3.social.invalidation.enabled=false",
            "app.phase3.workflow-consumer-enabled=false","app.booking.notice-consumer-enabled=false",
            "app.booking.async-accept-notice-enabled=true","app.business-cache.mode=TWO_LEVEL"})
    abstract static class Config extends NodeConfig {
        @MockitoSpyBean CacheMasterFence fence;
        /** 将本次预约、通知、帖子与排序的发送和消费绑定到临时主题及分离的消费组。 */
        @DynamicPropertySource static void resourcesForJourney(DynamicPropertyRegistry r) {
            r.add("app.booking.mq-enabled",()->true);
            r.add("app.booking.namesrv",()->posts.namesrv);
            r.add("app.phase3.topic.post",()->posts.topic);
            r.add("app.phase3.topic.social",()->posts.topic);
            r.add("app.phase3.topic.workflow",()->timers.topic);
            r.add("app.phase3.posts.bloom-group",()->posts.group("bloom"));
            r.add("app.phase3.rank.group",()->posts.group("rank"));
            r.add("app.booking.topic",()->timers.topic);
            r.add("app.booking.group-prefix",()->timers.topic);
            r.add("app.booking.notice-topic",()->notices.topic);
            r.add("app.booking.notice-group",()->notices.group("inbox"));
        }
    }
    /** 写入节点，承载认证、推广发布和预约流程，并在读取节点重启期间持续运行。 */
    @TestPropertySource(properties="phase1.node=writer") static class Writer extends Config {}
    /** 暂停帖子过滤器和接受通知消费的读取节点，用于检查有积压时的可读性。 */
    @TestPropertySource(properties="phase1.node=reader") static class PausedReader extends Config {}
    /** 沿用原消费组恢复两类订阅，并跟踪房源读取和通知落库，验证恢复后没有重复处理。 */
    @TestPropertySource(properties={"phase1.node=resumed","app.phase3.posts.bloom-consumer-enabled=true",
            "app.booking.notice-consumer-enabled=true"}) static class ResumedReader extends Config {
        @MockitoSpyBean(name="property.public") PropertyPublicLoader loader;
        @MockitoSpyBean BookingNoticeInbox inbox;
    }

    /** 保存同一虚构账号的编号、名称与登录凭证，让跨节点请求沿用该身份。 */
    record Account(long id,String name,String token) {}
    /** 准备临时密钥、数据库与三类消息主题，在独立节点上验证房东认证至预约付款和房源下架的完整关联。 */
    @Test void certifiedOwnerToPaidBookingAndUnpublishedPost() throws Exception {
        files=temp;
        var pair=KeyPairGenerator.getInstance("RSA").generateKeyPair();
        pem("private",pair.getPrivate().getEncoded());
        pem("public",pair.getPublic().getEncoded());
        Files.write(temp.resolve("owner.key"),new byte[32]);
        try (var db=new WalletTestDatabase("enjoy_rent_schema.sql","migrate_property_id_gate.sql",
                        "migrate_phase3_outbox.sql","migrate_phase3_posts.sql","migrate_workflow_due_indexes.sql");
             var postTopic=new IsolatedPropertyTopic("NORMAL","rank","bloom");
             var dueTopic=new IsolatedPropertyTopic("DELAY","consumer");
             var inboxTopic=new IsolatedPropertyTopic("NORMAL","inbox")) {
            database=db; posts=postTopic; timers=dueTopic; notices=inboxTopic;
            try (var a=new Node(Writer.class)) {
                try { journey(a,new JdbcTemplate(db.source())); }
                finally {
                    try(var keys=a.redis.scan(ScanOptions.scanOptions().match(ROOT+"*").count(128).build())) {
                        while(keys.hasNext()) a.redis.delete(keys.next());
                    }
                }
            }
        } finally { database=null; posts=null; timers=null; notices=null; }
    }

    /** 先在部分订阅暂停时完成认证、发布和付款，再恢复消费，核对帖子编号、接受通知和下架后的归属快照。 */
    private void journey(Node a,JdbcTemplate db) throws Exception {
        Phase3FeedHttpIT.grant(a);
        Phase3OwnerJourney.Listing listing;
        Phase3BookingJourney.Paid paid;
        Account tenant=register(a,"journey_tenant");
        long coop,post;
        try (var b=new Node(PausedReader.class)) {
            Phase3FeedHttpIT.grant(b);
            listing=Phase3OwnerJourney.publish(a,b,db);
            var creator=register(a,"journey_creator");
            var application=a.data(a.send("/api/me/creator-enrollment","POST",Map.of("displayName","验收作者","agreeRules",true,
                    "sampleType","DRAFT","draftBody","我记录了该出租单元的采光与看房路线。","requestId",UUID.randomUUID()),creator.token()),200);
            a.data(a.send("/api/admin/creator-applications/"+application.path("id").asLong()+"/review","POST",
                    Map.of("approve",true,"reason","原创样稿已核对"),listing.adminToken()),200);
            String creatorToken=login(a,creator.name());
            db.update("INSERT INTO community_post(author_user_id,title,body,photo_ids_json,status) VALUES(?,'hidden','sample','[]','HIDDEN')",tenant.id());
            assertThat(a.context.getApplicationContext().getBean(PostIdBloom.class).reconcile()).isTrue();
            assertThat(a.context.getApplicationContext().getBean(HomeRankRebuilder.class).rebuild()).isTrue();
            coop=a.data(a.send("/api/cooperations","POST",Map.of("unitId",listing.unit(),"arrivalFen",2000,"dealFen",10000,
                    "expiresAt",Instant.now().plus(Duration.ofDays(2)),"requestId",UUID.randomUUID()),creatorToken),200).path("id").asLong();
            b.data(b.send("/api/cooperations/"+coop+"/decision","POST",Map.of("version",0,"approve",true,"reason","同意授权"),listing.ownerToken()),200);
            post=a.data(a.send("/api/creator/posts","POST",Map.of("cooperationId",coop,"title","本次认证住房的出租单元",
                    "body","实际验收推广帖","photoFileIds",List.of()),creatorToken),200).path("id").asLong();
            String root=PREFIX+"{rec:home}:";
            String scores=root+a.redis.opsForValue().get(root+"current")+":scores";
            await().atMost(Duration.ofSeconds(30)).until(()->a.redis.opsForZSet().score(scores,String.valueOf(post))!=null);
            assertThat(b.data(b.send("/api/posts/"+post,"GET",null,null),200).path("unitId").asLong()).isEqualTo(listing.unit());
            assertThat(Phase3FeedHttpIT.member(b,PREFIX,post)).isFalse();
            paid=Phase3BookingJourney.acceptAndPay(a,b,db,listing.ownerToken(),tenant.token(),tenant.id(),listing.unit(),coop,post);
        }
        // Reopen the second process context with its paused subscriptions enabled, using the same group names.
        try(var b=new Node(ResumedReader.class)) {
            Phase3FeedHttpIT.grant(b);
            await().atMost(Duration.ofSeconds(45)).until(()->Phase3FeedHttpIT.member(b,PREFIX,post));
            Phase3BookingJourney.confirmNotice(b,db,paid,tenant.token());
            Phase3UnpublishJourney.verify(a,b,db,listing.property(),listing.unit(),listing.propertyVersion(),
                    listing.ownerToken(),coop,post,paid.booking());
            System.out.printf("PHASE3_JOURNEY application=%d housing=%d property=%d unit=%d cooperation=%d post=%d touch=%d booking=%d acceptedEvent=%d%n",
                    listing.application(),listing.housing(),listing.property(),listing.unit(),coop,post,paid.touch(),paid.booking(),paid.eventId());
        }
    }
    /** 从用户接口注册虚构账号后登录，保留服务端分配的编号供后续业务核对。 */
    private static Account register(Node node,String name) throws Exception {
        long id=node.data(node.send("/api/auth/register","POST",Map.of("username",name,"password","FixtureRent123!"),null),201).path("id").asLong();
        return new Account(id,name,login(node,name));
    }
    /** 按账号重新登录以获取当前角色对应的访问凭证。 */
    private static String login(Node node,String name) throws Exception {
        return node.data(node.send("/api/auth/login","POST",Map.of("username",name,"password","FixtureRent123!"),null),200).path("accessToken").asText();
    }
}
