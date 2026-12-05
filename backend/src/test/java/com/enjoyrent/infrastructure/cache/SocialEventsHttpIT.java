package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.RocketMqClients;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import com.enjoyrent.support.social.SocialService;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

/** Two HTTP nodes, two real consumer groups and a private MySQL database, topic and Redis prefix. */
class SocialEventsHttpIT {
    @TempDir Path work;
    static IsolatedPropertyTopic broker;
    static final String SOCIAL = DETAIL + "/social";
    static final String COMMENTS = DETAIL + "/comments";

    @TestPropertySource(properties={
            "phase1.group=social", "app.phase3.enabled=true", "app.phase3.rank.consumer-enabled=false",
            "app.phase3.rank.maintenance-enabled=false", "app.phase3.workflow-consumer-enabled=false",
            "app.phase3.posts.bloom-consumer-enabled=false", "app.phase3.posts.bloom-maintenance-enabled=false",
            "app.phase3.posts.expiry-delay-ms=3600000", "app.business-cache.mode=TWO_LEVEL"})
    abstract static class SocialNode extends NodeConfig {
        @DynamicPropertySource static void mq(DynamicPropertyRegistry env) {
            env.add("app.phase3.topic.social", () -> broker.topic);
            env.add("app.phase3.topic.post", () -> broker.topic);
            env.add("app.phase3.topic.workflow", () -> broker.topic);
            env.add("app.phase3.social.invalidation.group", () -> broker.group("invalidate"));
            env.add("app.phase3.social.notifications.group", () -> broker.group("notify"));
            env.add("app.booking.group-prefix", () -> broker.topic);
            env.add("app.booking.namesrv", () -> broker.namesrv);
        }
    }
    @TestPropertySource(properties="app.phase3.social.notifications.enabled=false")
    static class InvalidationNode extends SocialNode {}
    @TestPropertySource(properties="app.phase3.social.invalidation.enabled=false")
    static class NotificationNode extends SocialNode {
        @MockitoSpyBean SocialService notifications;
    }

    record User(long id, String token) {}
    private static User user(Node a, String name) throws Exception {
        var login = Map.of("username", name, "password", "FixtureRent123!");
        long id = a.data(a.send("/api/auth/register","POST",login,null),201).path("id").asLong();
        String token = a.data(a.send("/api/auth/login","POST",login,null),200).path("accessToken").asText();
        return new User(id, token);
    }

    @Test void pausedInboxDoesNotBlockTwoNodeInvalidation() throws Exception {
        files = work;
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        pem("private", pair.getPrivate().getEncoded());
        pem("public", pair.getPublic().getEncoded());
        Files.write(files.resolve("owner.key"), new byte[32]);
        try (var isolated = new WalletTestDatabase("enjoy_rent_schema.sql", "migrate_property_id_gate.sql",
                "create_property_stats_version.sql", "migrate_phase3_outbox.sql");
             var topic = new IsolatedPropertyTopic("NORMAL", "notify", "invalidate")) {
            database = isolated;
            broker = topic;
            try (var a = new Node(InvalidationNode.class)) {
                try (var b = new Node(NotificationNode.class)) {
                    var db = new JdbcTemplate(database.source());
                    String ownerToken = fixture(a);
                    var owner = new User(db.queryForObject("SELECT owner_user_id FROM rental_property WHERE id=42",Long.class),ownerToken);
                    var tenant = user(a, "social_reader");
                    var guest = user(b, "social_guest");
                    verifyConsumer(a, "invalidate");
                    verifyConsumer(b, "notify");
                    rollbackAndInval(a, b, db, owner, tenant);
                    comments(a, db, owner, tenant, guest);
                    follows(a, db, owner, tenant);
                    hide(a, owner);
                    await().atMost(Duration.ofSeconds(45)).until(() -> count(db,
                            "SELECT COUNT(*) FROM domain_event_outbox WHERE delivery_channel='SOCIAL' AND status<>'SENT'")==0);
                    System.out.printf("SOCIAL_HTTP events=%d notices=%d null_sources=%d%n",
                            count(db,"SELECT COUNT(*) FROM domain_event_outbox WHERE delivery_channel='SOCIAL'"),
                            count(db,"SELECT COUNT(*) FROM social_notification"),
                            count(db,"SELECT COUNT(*) FROM social_notification WHERE source_event_id IS NULL"));
                } finally {
                    try (var keysToRemove = a.redis.scan(ScanOptions.scanOptions().match(ROOT + "*").count(100).build())) {
                        while (keysToRemove.hasNext()) a.redis.delete(keysToRemove.next());
                    }
                }
            }
        } finally { database = null; broker = null; }
    }

    private void verifyConsumer(Node node, String suffix) {
        var app = node.context.getApplicationContext();
        assertThat(app.getBeansOfType(RocketSubscription.class).values()).extracting(RocketSubscription::group)
                .containsExactly(broker.group(suffix));
        await().atMost(Duration.ofSeconds(40)).until(() -> app.getBean(RocketMqClients.class).isReady()
                && node.cache.subscriptionReady());
    }

    private void rollbackAndInval(Node a, Node b, JdbcTemplate db, User owner, User tenant) throws Exception {
        var notifications = b.context.getApplicationContext().getBean(SocialService.class);
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            if (!resume.await(60,TimeUnit.SECONDS)) throw new IllegalStateException("test inbox pause expired");
            return call.callRealMethod();
        }).when(notifications).deliver(anyString(),any());
        try {
            for (Node node : List.of(a,b)) {
                assertThat(node.data(node.send(SOCIAL,"GET",null,owner.token()),200).path("likeCount").asLong()).isZero();
            }
            db.execute("CREATE TRIGGER fail_social BEFORE INSERT ON domain_event_outbox FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated rollback'");
            try {
                assertThat(a.send(DETAIL+"/like","PUT",null,tenant.token()).statusCode()).isGreaterThanOrEqualTo(500);
                assertThat(count(db,"SELECT COUNT(*) FROM property_post_like WHERE property_id=42")).isZero();
                assertThat(count(db,"SELECT COALESCE(MAX(version),0) FROM property_stats_version WHERE property_id=42")).isZero();
            } finally { db.execute("DROP TRIGGER fail_social"); }
            for (int i=0; i<2; i++) assertThat(a.data(a.send(DETAIL+"/like","PUT",null,tenant.token()),200).path("likeCount").asLong()).isOne();
            assertThat(entered.await(45,TimeUnit.SECONDS)).isTrue();
            await().atMost(Duration.ofSeconds(45)).until(() -> a.cache.localVersion("property.stats",42)==1 && b.cache.localVersion("property.stats",42)==1);
            String key = ROOT + "social:property.stats:42";
            assertThat(b.redis.opsForValue().get(key + ":version")).isEqualTo("1");
            assertThat(b.redis.hasKey(key)).isFalse();
            for (Node node : List.of(a,b)) assertThat(node.data(node.send(SOCIAL,"GET",null,owner.token()),200).path("likeCount").asLong()).isOne();
            assertThat(b.redis.opsForHash().get(key,"likes")).isEqualTo("1");
            assertThat(count(db,"SELECT COUNT(*) FROM social_notification")).isZero();
            assertThat(count(db,"SELECT COUNT(*) FROM domain_event_outbox WHERE event_type='PropertyInteraction'")).isOne();
            System.out.println("SOCIAL_PAUSED inbox=0 L1_A=1 L1_B=1 RedisFloor=1 HTTP_likes_A_B=1,1");
        } finally { resume.countDown(); }
        awaitCount(db,1,"SELECT COUNT(*) FROM social_notification WHERE kind='LIKE'");
        long notice = count(db,"SELECT id FROM social_notification WHERE kind='LIKE'");
        b.data(b.send("/api/activity-notifications/"+notice+"/read","POST",null,owner.token()),200);
        var readAt = db.queryForObject("SELECT read_at FROM social_notification WHERE id=?", java.sql.Timestamp.class,notice);
        String key = db.queryForObject("SELECT source_event_id FROM social_notification WHERE id=?",String.class,notice);
        var mq = a.context.getApplicationContext().getBean(RocketMqClients.class);
        mq.sendJson(broker.topic,"PropertyInteraction",key,new DomainOutbox.Reference(key,"PropertyInteraction",1));
        verify(notifications,timeout(45000).atLeast(2)).deliver(eq(key),any());
        a.data(a.send(DETAIL+"/like","DELETE",null,tenant.token()),200);
        a.data(a.send(DETAIL+"/like","DELETE",null,tenant.token()),200);
        a.data(a.send(DETAIL+"/like","PUT",null,tenant.token()),200);
        a.data(a.send(DETAIL+"/favorite","PUT",null,tenant.token()),200);
        a.data(a.send(DETAIL+"/favorite","DELETE",null,tenant.token()),200);
        awaitCount(db,3,"SELECT COUNT(*) FROM social_notification WHERE kind IN ('FAVORITE','LIKE')");
        assertThat(db.queryForObject("SELECT read_at FROM social_notification WHERE id=?",java.sql.Timestamp.class,notice)).isEqualTo(readAt);
        assertThat(count(db,"SELECT COUNT(DISTINCT source_event_id) FROM social_notification WHERE kind='LIKE'")).isEqualTo(2);
        assertThat(count(db,"SELECT version FROM property_stats_version WHERE property_id=42")).isEqualTo(5);
    }

    private void comments(Node a, JdbcTemplate db, User owner, User tenant, User guest) throws Exception {
        var rootBody = Map.of("body","原评论","requestId",UUID.randomUUID());
        long parent = a.data(a.send(COMMENTS,"POST",rootBody,tenant.token()),200).path("id").asLong();
        assertThat(a.data(a.send(COMMENTS,"POST",rootBody,tenant.token()),200).path("id").asLong()).isEqualTo(parent);
        long own = reply(a,owner,parent);
        long both = reply(a,guest,parent);
        long toOwner = reply(a,guest,own);
        long toSelf = reply(a,tenant,parent);
        var invalid = Map.of("body","不能跨房源回复","requestId",UUID.randomUUID(),"replyToCommentId",parent);
        a.data(a.send("/api/properties/30/comments","POST",invalid,guest.token()),404);
        for (var id : List.of(parent,own,toOwner,toSelf)) awaitCount(db,1,"SELECT COUNT(*) FROM social_notification WHERE comment_id=?",id);
        awaitCount(db,2,"SELECT COUNT(*) FROM social_notification WHERE comment_id=?",both);
        assertThat(db.queryForList("SELECT recipient_user_id FROM social_notification WHERE comment_id=?",Long.class,both))
                .containsExactlyInAnyOrder(owner.id(),tenant.id());
        assertThat(count(db,"SELECT recipient_user_id FROM social_notification WHERE comment_id=?",own)).isEqualTo(tenant.id());
        assertThat(count(db,"SELECT recipient_user_id FROM social_notification WHERE comment_id=?",toSelf)).isEqualTo(owner.id());
        assertThat(count(db,"SELECT recipient_user_id FROM social_notification WHERE comment_id=?",toOwner)).isEqualTo(owner.id());
        for (int i=0;i<2;i++) a.data(a.send(COMMENTS+"/"+parent,"DELETE",null,tenant.token()),200);
        a.data(a.send(COMMENTS,"POST",invalid,guest.token()),404);
        assertThat(count(db,"SELECT version FROM property_stats_version WHERE property_id=42")).isEqualTo(11);
        var inbox = a.data(a.send("/api/activity-notifications?category=comments","GET",null,owner.token()),200);
        var deleted = inbox.path("items").valueStream().filter(i -> i.path("commentId").asLong()==parent).findFirst().orElseThrow();
        assertThat(deleted.path("commentDeleted").asBoolean()).isTrue();
        assertThat(deleted.get("body").isNull()).isTrue();
    }

    private long reply(Node a, User author, long parent) throws Exception {
        return a.data(a.send(COMMENTS,"POST",Map.of("body","回复","requestId",UUID.randomUUID(),"replyToCommentId",parent),author.token()),200)
                .path("id").asLong();
    }

    private void follows(Node a, JdbcTemplate db, User owner, User tenant) throws Exception {
        String path = "/api/users/"+owner.id()+"/follow";
        a.data(a.send(path,"PUT",null,tenant.token()),200);
        a.data(a.send(path,"PUT",null,tenant.token()),200);
        a.data(a.send(path,"DELETE",null,tenant.token()),200);
        awaitCount(db,1,"SELECT COUNT(*) FROM social_notification WHERE kind='FOLLOW' AND recipient_user_id=?",owner.id());
        var first = a.data(a.send("/api/activity-notifications?category=follows","GET",null,owner.token()),200).path("items").get(0);
        assertThat(first.path("relationship").path("followsMe").asBoolean()).isFalse();
        a.data(a.send(path,"PUT",null,tenant.token()),200);
        a.data(a.send("/api/users/"+tenant.id()+"/follow","PUT",null,owner.token()),200);
        awaitCount(db,3,"SELECT COUNT(*) FROM social_notification WHERE kind='FOLLOW'");
        var relation = a.data(a.send(path,"GET",null,tenant.token()),200);
        assertThat(relation.path("following").asBoolean()).isTrue();
        assertThat(relation.path("followsMe").asBoolean()).isTrue();
    }

    private void hide(Node a, User owner) throws Exception {
        a.data(a.send("/api/owner/properties/42/publication","PUT",Map.of("published",false,"version",17),owner.token()),200);
        var inbox = a.data(a.send("/api/activity-notifications?category=comments","GET",null,owner.token()),200);
        assertThat(inbox.path("items").size()).isPositive();
        for (var item : inbox.path("items")) {
            assertThat(item.path("propertyAvailable").asBoolean()).isFalse();
            for (String field : List.of("body","photoFileId","propertyTitle")) assertThat(item.get(field).isNull()).as(field).isTrue();
        }
    }

    private long count(JdbcTemplate db, String sql, Object... args) {
        return db.queryForObject(sql,Long.class,args);
    }
    private void awaitCount(JdbcTemplate db,long expected,String sql,Object... args) {
        await().atMost(Duration.ofSeconds(45)).until(() -> count(db,sql,args)==expected);
    }
}
