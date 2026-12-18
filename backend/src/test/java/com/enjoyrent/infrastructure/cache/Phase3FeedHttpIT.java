package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.promotion.ranking.HomeRankRebuilder;
import com.enjoyrent.promotion.ranking.HomeRankQuery;
import com.enjoyrent.promotion.ranking.PostIdBloom;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.LongCodec;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 验证首页排序与帖子编号过滤器独立消费事件。暂停过滤器更新时，新帖仍应可读且参与排序，消费恢复后再核对遗漏的编号。 */
class Phase3FeedHttpIT {
    @TempDir Path temp;
    static IsolatedPropertyTopic topic,timers;
    static final String PREFIX=ROOT+"feed:";
    /** 为排序测试启用第三阶段事件，暂停定时重建、帖子过滤器消费及无关订阅，让测试控制数据发布时机。 */
    @TestPropertySource(properties={"phase1.group=feed","app.phase3.enabled=true","app.phase3.rank.maintenance-enabled=false",
            "app.phase3.posts.bloom-maintenance-enabled=false","app.phase3.posts.bloom-consumer-enabled=false",
            "app.phase3.social.notifications.enabled=false","app.phase3.social.invalidation.enabled=false",
            "app.phase3.workflow-consumer-enabled=false"})
    abstract static class Config extends NodeConfig {
        @MockitoSpyBean CacheMasterFence fence;
        /** 注册本次测试的普通、延时主题与独立消费组，让排序和过滤器各自推进消费进度。 */
        @DynamicPropertySource static void config(DynamicPropertyRegistry r) {
            r.add("app.phase3.topic.post",()->topic.topic);
            r.add("app.phase3.topic.social",()->topic.topic);
            r.add("app.phase3.topic.workflow",()->timers.topic);
            r.add("app.phase3.posts.bloom-group",()->topic.group("bloom"));
            r.add("app.phase3.rank.group",()->topic.group("rank"));
            r.add("app.booking.group-prefix",()->topic.topic);
            r.add("app.booking.namesrv",()->topic.namesrv);
        }
    }
    /** 写入节点，允许测试在计算排序分数时暂停重建，模拟并发互动。 */
    @TestPropertySource(properties="phase1.node=writer") static class Writer extends Config {
        @MockitoSpyBean HomeRankQuery scores;
    }
    /** 读取节点，验证过滤器尚未收到新帖编号时的详情和首页结果。 */
    @TestPropertySource(properties="phase1.node=reader") static class Reader extends Config {}
    /** 按原消费组恢复帖子过滤器订阅的节点，负责验证积压事件补齐。 */
    @TestPropertySource(properties={"phase1.node=resumed","app.phase3.posts.bloom-consumer-enabled=true"})
    static class Resumed extends Config {}

    /** 在独立数据库和消息主题上暂停过滤器消费，验证排序正常更新，重启读取节点后检查新帖已加入过滤器。 */
    @Test void rankContinuesWhilePostIdConsumerIsPaused() throws Exception {
        files=temp;
        var pair=KeyPairGenerator.getInstance("RSA").generateKeyPair();
        pem("private",pair.getPrivate().getEncoded()); pem("public",pair.getPublic().getEncoded());
        Files.write(temp.resolve("owner.key"),new byte[32]);
        try (var db=new WalletTestDatabase("enjoy_rent_schema.sql","migrate_property_id_gate.sql",
                "migrate_phase3_outbox.sql","migrate_phase3_posts.sql");
             var broker=new IsolatedPropertyTopic("NORMAL","rank","bloom");
             var due=new IsolatedPropertyTopic("DELAY")) {
            database=db; topic=broker; timers=due;
            try (var a=new Node(Writer.class)) {
                try {
                    grant(a);
                    JdbcTemplate jdbc=new JdbcTemplate(db.source());
                    long post;
                    try (var b=new Node(Reader.class)) {
                        grant(b);
                        post=verifyFeed(a,b,jdbc);
                    }
                    try (var resumed=new Node(Resumed.class)) {
                        grant(resumed);
                        await(() -> member(resumed,post));
                        System.out.println("PHASE3_POST_BLOOM resumed=true member=true");
                    }
                } finally {
                    try(var keys=a.redis.scan(ScanOptions.scanOptions().match(ROOT+"*").count(128).build())) {
                        while(keys.hasNext()) a.redis.delete(keys.next());
                    }
                }
            }
        } finally {database=null;topic=null;timers=null;}
    }

    /** 贯通发布、阅读、点赞和下架，检查阅读状态隔离、旧事件重投与排序缺失时的回退，并返回待补录的帖子编号。 */
    private long verifyFeed(Node a,Node b,JdbcTemplate db) throws Exception {
        String owner=fixture(a);
        var credentials=Map.of("username","rank_creator","password","FixtureRent123!");
        long user=a.data(a.send("/api/auth/register","POST",credentials,null),201).path("id").asLong();
        db.update("INSERT INTO user_role(user_id,role) VALUES(?,'CREATOR')",user);
        String creator=a.data(a.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
        db.update("INSERT INTO community_post(id,author_user_id,title,body,photo_ids_json,status) VALUES(9,?,'old','old','[]','HIDDEN')",user);
        assertThat(bean(a,PostIdBloom.class).reconcile()).isTrue();
        assertThat(bean(a,HomeRankRebuilder.class).rebuild()).isTrue();
        var offer=a.data(a.send("/api/cooperations","POST",Map.of("unitId",42,"arrivalFen",500,"dealFen",1000,
                "expiresAt",Instant.now().plus(Duration.ofDays(1)),"requestId",UUID.randomUUID()),creator),200);
        long coop=offer.path("id").asLong();
        a.data(a.send("/api/cooperations/"+coop+"/decision","POST",Map.of("version",0,"approve",true,"reason","同意"),owner),200);
        var post=a.data(a.send("/api/creator/posts","POST",Map.of("cooperationId",coop,"title","在架单元","body","公开样稿","photoFileIds",List.of()),creator),200);
        long id=post.path("id").asLong();
        assertThat(id).isGreaterThan(9);
        assertThat(member(b,id)).isFalse();
        assertThat(b.data(b.send("/api/posts/"+id,"GET",null,null),200).path("id").asLong()).isEqualTo(id);
        String root=PREFIX+"{rec:home}:";
        String active=a.redis.opsForValue().get(root+"current");
        String scores=root+active+":scores", versions=root+active+":versions";
        await(() -> a.redis.opsForZSet().score(scores,""+id)!=null);
        b.data(b.send("/api/posts/"+id+"/view","PUT",null,creator),200);
        JsonNode items=home(b,creator);
        assertThat(items.size()).isOne();
        assertThat(items.get(0).path("postViewed").asBoolean()).isTrue();
        assertThat(items.get(0).path("monthlyRentFen").asLong()).isEqualTo(180000);
        assertThat(home(b,null).get(0).path("postViewed").asBoolean()).isFalse();
        assertThat(member(b,id)).isFalse();
        double base=a.redis.opsForZSet().score(scores,""+id);
        a.data(a.send("/api/posts/"+id+"/like","PUT",null,owner),200);
        await(() -> "2".equals(a.redis.opsForHash().get(versions,""+id)));
        assertThat(a.redis.opsForZSet().score(scores,""+id)-base).isCloseTo(1.0,org.assertj.core.data.Offset.offset(0.000001));
        a.data(a.send("/api/owner/properties/42/publication","PUT",Map.of("version",17,"published",false),owner),200);
        assertThat(home(b,creator).size()).as("already-cached IDs must pass current eligibility").isZero();
        await(() -> a.redis.opsForZSet().score(scores,""+id)==null);
        String key=db.queryForObject("SELECT event_id FROM domain_event_outbox WHERE event_type='POST_CREATED' AND aggregate_id=?",String.class,id);
        var replay=new DomainOutbox.Reference(key,"POST_CREATED",1);
        var rank=bean(a,RocketMqClients.class);
        rank.sendJson(topic.topic,"POST_CREATED",key,replay);
        // A synchronous replay additionally proves the old fact has been processed before asserting the tombstone.
        var route=(RocketSubscription)a.context.getApplicationContext().getBean("postRanking");
        assertThat(route.handler().receive(key,a.json.writeValueAsBytes(replay))).isTrue();
        assertThat(a.redis.opsForZSet().score(scores,""+id)).isNull();
        assertThat(a.redis.opsForHash().get(versions,""+id)).isEqualTo("3");
        assertThat(a.redis.getExpire(scores)).isEqualTo(-1L);
        assertThat(bean(a,HomeRankRebuilder.class).rebuild()).isTrue();
        assertThat(a.redis.getExpire(scores)).isBetween(595L,600L);
        assertThat(a.redis.opsForValue().get(root+"current")).isNotEqualTo(active);
        // Newest-eligible fallback, exercised from a node with no prior first-page entry.
        String newer=a.redis.opsForValue().get(root+"current");
        a.redis.delete(root+newer+":scores");
        long plain=a.data(a.send("/api/posts","POST",Map.of("title","普通帖","body","独立内容","photoFileIds",List.of(),
                "province","浙江省","city","杭州市","district","西湖区"),creator),200).path("id").asLong();
        assertThat(home(a,null).get(0).path("id").asLong()).isEqualTo(plain);
        assertThat(bean(a,HomeRankRebuilder.class).rebuild()).isTrue();
        verifyRebuildCatchup(a,b,db,root,plain,owner);
        verifyRefill(a,b,db,root,user);
        System.out.printf("PHASE3_FEED high=9 post=%d backlogCold=200 rankedBeforeBloom=true viewerSeparated=true hiddenCount=0 tombstone=3 fallbackPost=%d%n",id,plain);
        return id;
    }
    /** 在重建读完旧分数后并发提交评论和收藏，验证发布的新一代已吸收最新版本且待处理记录全部清空。 */
    private void verifyRebuildCatchup(Node a,Node b,JdbcTemplate db,String root,long post,String actor) throws Exception {
        var captured=new CountDownLatch(1);
        var proceed=new CountDownLatch(1);
        var scores=bean(a,HomeRankQuery.class);
        var before=scores.score(post);
        doAnswer(invocation -> {
            Object projection=invocation.callRealMethod();
            if (Thread.currentThread().getName().equals("test-rank-builder") && captured.getCount()>0) {
                captured.countDown();
                if (!proceed.await(25,TimeUnit.SECONDS)) throw new AssertionError("rank write did not complete");
            }
            return projection;
        }).when(scores).score(post);
        try (var thread=Executors.newSingleThreadExecutor(Thread.ofPlatform().name("test-rank-builder").factory())) {
            var publishing=thread.submit(bean(a,HomeRankRebuilder.class)::rebuild);
            try {
                assertThat(captured.await(20,TimeUnit.SECONDS)).isTrue();
                String stage=a.redis.opsForValue().get(root+"stage");
                assertThat(a.redis.getExpire(root+stage+":scores")).isBetween(1770L,1800L);
                String path="/api/posts/"+post+"/comments";
                for (int i=0;i<2;i++) b.data(b.send(path,"POST",Map.of("body","同一用户评论 "+i,"requestId",UUID.randomUUID()),actor),200);
                for (int i=0;i<2;i++) b.data(b.send("/api/favorites/"+post,"PUT",null,actor),200);
                assertThat(db.queryForObject("SELECT COUNT(*) FROM home_rank_dirty WHERE post_id=?",Long.class,post)).isOne();
            } finally {proceed.countDown();}
            assertThat(publishing.get(25,TimeUnit.SECONDS)).isTrue();
        }
        String live=a.redis.opsForValue().get(root+"current");
        assertThat(a.redis.opsForHash().get(root+live+":versions",String.valueOf(post))).isEqualTo("4");
        assertThat(a.redis.opsForZSet().score(root+live+":scores",String.valueOf(post))-before.score())
                .as("two comments from one person and one favorite give weight six").isCloseTo(Math.log(6)/Math.log(2),org.assertj.core.data.Offset.offset(1e-8));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM home_rank_dirty",Long.class)).isZero();
        System.out.println("PHASE3_BUILD scannedVersion=1 concurrentVersion=4 publishedVersion=4 weight=6 dirtyRemaining=0");
    }

    /** 隐藏缓存中排在最前的六十篇帖子，检查首页按顺序从后续可见帖子补满六条。 */
    private void verifyRefill(Node a,Node b,JdbcTemplate db,String root,long user) throws Exception {
        // Fill the head with 60 more recent articles, then change their visibility while the reader retains candidate IDs.
        db.update("""
                INSERT INTO community_post(author_user_id,title,body,photo_ids_json,created_at)
                WITH RECURSIVE n AS (SELECT 1 AS i UNION ALL SELECT i+1 FROM n WHERE i<66)
                SELECT ?,CONCAT('refill',i),'sample','[]',TIMESTAMPADD(SECOND,i,TIMESTAMPADD(DAY,14,UTC_TIMESTAMP())) FROM n
                """,user);
        assertThat(bean(a,HomeRankRebuilder.class).rebuild()).isTrue();
        TimeUnit.MILLISECONDS.sleep(5100);
        assertThat(home(b,null).get(0).path("title").asText()).isEqualTo("refill66");
        db.update("UPDATE community_post SET status='HIDDEN' WHERE title LIKE 'refill%' AND CAST(SUBSTR(title,7) AS UNSIGNED)>6");
        var result=b.data(b.send("/api/posts?page=1&size=6","GET",null,null),200).path("items");
        assertThat(result.size()).isEqualTo(6);
        for (int i=0;i<6;i++) assertThat(result.get(i).path("title").asText()).isEqualTo("refill"+(6-i));
        System.out.println("PHASE3_REFILL cachedStale=60 returnedEligible=6 order=6..1");
    }
    /** 取得指定访问者的首页列表，便于比较登录用户和匿名用户的阅读状态。 */
    private JsonNode home(Node node,String token) throws Exception {
        return node.data(node.send("/api/posts","GET",null,token),200).path("items");
    }
    /** 用独立 Redis 的实际进程标识模拟当前主节点许可，仅供非故障演练的节点使用。 */
    static void grant(Node node) {
        try(var connection=node.redis.getConnectionFactory().getConnection()) {
            String id=connection.serverCommands().info("server").getProperty("run_id");
            doReturn(Optional.of(new CacheMasterFence.Permit(id,0,"phase3"))).when(bean(node,CacheMasterFence.class)).current();
        }
    }
    /** 检查本场景的当前帖子过滤器是否已收到指定编号。 */
    private static boolean member(Node node,long id) {
        return member(node,PREFIX,id);
    }
    /** 从给定缓存前缀定位启用中的过滤器代次，用 Redisson 检查帖子编号的成员关系。 */
    static boolean member(Node node,String cachePrefix,long id) {
        String prefix=cachePrefix+"{bf:post:v2}";
        Object generation=node.redis.opsForHash().get(prefix+":meta","active");
        assertThat(generation).isNotNull();
        return bean(node,RedissonClient.class).<Long>getBloomFilter(prefix+":gen:"+generation,LongCodec.INSTANCE).contains(id);
    }
    /** 从指定节点的独立应用上下文取得组件，避免把不同节点的状态混用。 */
    private static <T>T bean(Node node,Class<T> type) {return node.context.getApplicationContext().getBean(type);}
    /** 在限定时间内轮询消费结果，若消息始终未生效则使测试失败。 */
    private static void await(BooleanSupplier condition) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(65);
        while(!condition.getAsBoolean()) {if(System.nanoTime()>end) throw new AssertionError("timeout waiting for broker");Thread.sleep(50);}
    }
}
