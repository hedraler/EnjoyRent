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

/** One linked set of identity, housing, unit, post, source, booking, ledger and inbox IDs. */
class Phase3JourneyHttpIT {
    @TempDir Path temp;
    static final String PREFIX=ROOT+"journey:";
    static IsolatedPropertyTopic posts, timers, notices;
    @ActiveProfiles("demo")
    @TestPropertySource(properties={"phase1.group=journey","app.phase3.enabled=true","app.phase3.rank.maintenance-enabled=false",
            "app.phase3.posts.bloom-maintenance-enabled=false","app.phase3.posts.bloom-consumer-enabled=false",
            "app.phase3.social.notifications.enabled=false","app.phase3.social.invalidation.enabled=false",
            "app.phase3.workflow-consumer-enabled=false","app.booking.notice-consumer-enabled=false",
            "app.booking.async-accept-notice-enabled=true","app.business-cache.mode=TWO_LEVEL"})
    abstract static class Config extends NodeConfig {
        @MockitoSpyBean CacheMasterFence fence;
        @DynamicPropertySource static void resourcesForJourney(DynamicPropertyRegistry r) {
            r.add("app.booking.mq-enabled",()->true);
            r.add("app.booking.namesrv",()->posts.namesrv);
            r.add("app.phase3.topic.post",()->posts.topic);
            r.add("app.phase3.posts.bloom-group",()->posts.group("bloom"));
            r.add("app.phase3.rank.group",()->posts.group("rank"));
            r.add("app.booking.topic",()->timers.topic);
            r.add("app.booking.group-prefix",()->timers.topic);
            r.add("app.booking.notice-topic",()->notices.topic);
            r.add("app.booking.notice-group",()->notices.group("inbox"));
        }
    }
    @TestPropertySource(properties="phase1.node=writer") static class Writer extends Config {}
    @TestPropertySource(properties="phase1.node=reader") static class PausedReader extends Config {}
    @TestPropertySource(properties={"phase1.node=resumed","app.phase3.posts.bloom-consumer-enabled=true",
            "app.booking.notice-consumer-enabled=true"}) static class ResumedReader extends Config {
        @MockitoSpyBean(name="property.public") PropertyPublicLoader loader;
        @MockitoSpyBean BookingNoticeInbox inbox;
    }

    record Account(long id,String name,String token) {}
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
    private static Account register(Node node,String name) throws Exception {
        long id=node.data(node.send("/api/auth/register","POST",Map.of("username",name,"password","FixtureRent123!"),null),201).path("id").asLong();
        return new Account(id,name,login(node,name));
    }
    private static String login(Node node,String name) throws Exception {
        return node.data(node.send("/api/auth/login","POST",Map.of("username",name,"password","FixtureRent123!"),null),200).path("accessToken").asText();
    }
}
