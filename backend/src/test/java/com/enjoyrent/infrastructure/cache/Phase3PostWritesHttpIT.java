package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.infrastructure.messaging.RocketMqClients;
import com.enjoyrent.promotion.ranking.HomeRankQuery;
import com.enjoyrent.promotion.ranking.PostCooperationExpiry;
import com.enjoyrent.promotion.ranking.PostIdBloom;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;

/** Exercises committed source facts with delivery stopped. Broker fan-out is covered by Phase3FeedHttpIT. */
class Phase3PostWritesHttpIT {
    @TempDir Path temp;
    @TestPropertySource(properties={"phase1.group=post-writes","app.phase3.enabled=true",
        "app.phase3.rank.maintenance-enabled=false","app.phase3.posts.bloom-maintenance-enabled=false","app.phase3.posts.bloom-batch-size=1",
        "app.phase3.posts.expiry-delay-ms=3600000"})
    static class Writer extends NodeConfig {
        @MockitoBean RocketMqClients delivery;
        @MockitoSpyBean CacheMasterFence fence;
        @MockitoSpyBean JdbcTemplate jdbc;
    }
    @Test void writesRollbackRetriesExpiryAndIdCoverage() throws Exception {
        files=temp;
        var pair=KeyPairGenerator.getInstance("RSA").generateKeyPair();
        pem("private",pair.getPrivate().getEncoded()); pem("public",pair.getPublic().getEncoded());
        Files.write(temp.resolve("owner.key"),new byte[32]);
        try (var isolated=new WalletTestDatabase("enjoy_rent_schema.sql","migrate_phase3_outbox.sql","migrate_phase3_posts.sql")) {
            database=isolated;
            try(var node=new Node(Writer.class)) {
                var db=new JdbcTemplate(isolated.source());
                try {
                    String owner=fixture(node);
                    long author=db.queryForObject("SELECT owner_user_id FROM rental_property WHERE id=42",Long.class);
                    String title="post-write-regression";
                    var ordinary=Map.of("title",title,"body","验收正文","photoFileIds",List.of(),
                        "province","浙江省","city","杭州市","district","西湖区");
                    db.execute("CREATE TRIGGER fail_post_fact BEFORE INSERT ON domain_event_outbox FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='injected failure'");
                    try {
                        assertThat(node.send("/api/posts","POST",ordinary,owner).statusCode()).isGreaterThanOrEqualTo(500);
                        assertThat(db.queryForObject("SELECT COUNT(*) FROM community_post WHERE title=?",Long.class,title)).isZero();
                    } finally { db.execute("DROP TRIGGER fail_post_fact"); }
                    long post=node.data(node.send("/api/posts","POST",ordinary,owner),200).path("id").asLong();
                    verifyInteractions(node,db,post,owner);
                    verifyCoverage(node,db,post,owner);
                    verifyAllocationGate(node,db,author);
                    verifyPublicationDuringScan(node,owner,ordinary);
                    verifyCooperation(node,db,owner,author);
                } finally {
                    try(var keys=node.redis.scan(ScanOptions.scanOptions().match(ROOT+"*").count(128).build())) {
                        while(keys.hasNext()) node.redis.delete(keys.next());
                    }
                }
            }
        } finally { database=null; }
    }

    private void verifyInteractions(Node n,JdbcTemplate db,long id,String token) throws Exception {
        String path="/api/posts/"+id;
        var rank=n.context.getApplicationContext().getBean(HomeRankQuery.class);
        double baseline=rank.score(id).score();
        for (int repeat=0;repeat<2;repeat++) {
            n.data(n.send(path+"/like","PUT",null,token),200);
            n.data(n.send("/api/favorites/"+id,"PUT",null,token),200);
        }
        var first=Map.of("body","首次评论","requestId",UUID.randomUUID());
        long parent=n.data(n.send(path+"/comments","POST",first,token),200).path("id").asLong();
        assertThat(n.data(n.send(path+"/comments","POST",first,token),200).path("id").asLong()).isEqualTo(parent);
        long reply=n.data(n.send(path+"/comments","POST",Map.of("body","同一作者回复","requestId",UUID.randomUUID(),
                     "replyToCommentId",parent),token),200).path("id").asLong();
        assertThat(rank.score(id).score()-baseline).isCloseTo(Math.log(7)/Math.log(2),within(1e-7));
        assertThat(version(db,id)).isEqualTo(5);
        n.data(n.send(path+"/comments/"+reply,"DELETE",null,token),200);
        n.data(n.send(path+"/comments/"+parent,"DELETE",null,token),200);
        assertThat(n.send(path+"/comments/"+parent,"DELETE",null,token).statusCode()).isEqualTo(404);
        for (int repeat=0;repeat<2;repeat++) {
            n.data(n.send(path+"/like","DELETE",null,token),200);
            n.data(n.send("/api/favorites/"+id,"DELETE",null,token),200);
        }
        assertThat(rank.score(id).score()).isCloseTo(baseline,within(1e-7));
        assertThat(version(db,id)).isEqualTo(9);
        var versions=db.queryForList("SELECT aggregate_version FROM domain_event_outbox WHERE aggregate_type='POST' AND aggregate_id=? ORDER BY aggregate_version",Long.class,id);
        assertThat(versions).containsExactly(1L,2L,3L,4L,5L,6L,7L,8L,9L);
        System.out.println("POST_WRITES createFailureRolledBack=true like/favoriteRetriesIdempotent=true sameAuthorWeight=7 versions="+versions);
    }

    private void verifyCoverage(Node n,JdbcTemplate db,long id,String token) throws Exception {
        var app=n.context.getApplicationContext();
        var ids=app.getBean(PostIdBloom.class);
        try(var conn=n.redis.getConnectionFactory().getConnection()) {
            String run=conn.serverCommands().info("server").getProperty("run_id");
            doReturn(Optional.of(new CacheMasterFence.Permit(run,0,"posts-write-test"))).when(app.getBean(CacheMasterFence.class)).current();
        }
        assertThat(id).as("rolled-back ID precedes the committed post").isGreaterThan(1);
        assertThat(ids.reconcile()).isTrue();
        long before=n.sql.statements.sum();
        assertThat(n.send("/api/posts/"+(id-1),"GET",null,null).statusCode()).isEqualTo(404);
        assertThat(n.sql.statements.sum()-before).as("covered missing post needs no SQL").isZero();
        n.data(n.send("/api/posts/"+id+"/hide","POST",Map.of("version",0,"reason","隐藏"),token),200);
        assertThat(n.send("/api/posts/"+id,"GET",null,null).statusCode()).isEqualTo(404);
        assertThat(version(db,id)).isEqualTo(10);
        String root=ROOT+"post-writes:{bf:post:v2}";
        Object generation=n.redis.opsForHash().get(root+":meta","active");
        assertThat(app.getBean(org.redisson.api.RedissonClient.class)
            .<Long>getBloomFilter(root+":gen:"+generation,org.redisson.client.codec.LongCodec.INSTANCE).contains(id)).isTrue();
        System.out.printf("POST_BLOOM coveredHole=%d sql=0 hidden=%d stillMember=true%n",id-1,id);
    }
    private void verifyCooperation(Node n,JdbcTemplate db,String owner,long ownerId) throws Exception {
        var credentials=Map.of("username","posts_it_creator","password","FixtureRent123!");
        long user=n.data(n.send("/api/auth/register","POST",credentials,null),201).path("id").asLong();
        assertThat(user).isNotEqualTo(ownerId);
        db.update("INSERT INTO user_role(user_id,role) VALUES(?,'CREATOR')",user);
        String creator=n.data(n.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
        for (boolean expire : List.of(false,true)) {
            long coop=n.data(n.send("/api/cooperations","POST", Map.of("unitId",42,"arrivalFen",500,"dealFen",1000,
                    "expiresAt",Instant.now().plus(Duration.ofDays(1)),"requestId",UUID.randomUUID()),creator),200).path("id").asLong();
            var input=Map.of("cooperationId",coop,"title","授权推广","body","当前单元","photoFileIds",List.of());
            assertThat(n.send("/api/creator/posts","POST",input,creator).statusCode()).isEqualTo(409);
            n.data(n.send("/api/cooperations/"+coop+"/decision","POST",Map.of("version",0,"approve",true,"reason","接受"),owner),200);
            long post=n.data(n.send("/api/creator/posts","POST",input,creator),200).path("id").asLong();
            if (expire) {
                db.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",coop);
                n.context.getApplicationContext().getBean(PostCooperationExpiry.class).expireDue();
                n.context.getApplicationContext().getBean(PostCooperationExpiry.class).expireDue();
            } else {
                n.data(n.send("/api/cooperations/"+coop+"/revoke","POST",Map.of("version",1,"reason","撤销"),owner),200);
            }
            assertThat(version(db,post)).isEqualTo(2);
            assertThat(n.context.getApplicationContext().getBean(HomeRankQuery.class).score(post).eligible()).isFalse();
            assertThat(n.send("/api/creator/posts","POST",input,creator).statusCode()).isEqualTo(409);
        }
        System.out.println("POST_COOP pending=409 revoked=409 expired=409 expiryRetriesIdempotent=true");
    }

    private void verifyAllocationGate(Node n,JdbcTemplate db,long author) throws Exception {
        var app=n.context.getApplicationContext();
        var reconciler=app.getBean(PostIdBloom.class);
        var tx=new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(db.getDataSource()));
        var allocated=new CompletableFuture<Long>();
        var finish=new CountDownLatch(1);
        String insert="INSERT INTO community_post(author_user_id,title,body,photo_ids_json) VALUES(?,'批量导入','内容','[]')";
        try(var worker=Executors.newVirtualThreadPerTaskExecutor()) {
            var low=worker.submit(() -> tx.executeWithoutResult(s -> {
                db.update(insert,author);
                allocated.complete(db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
                try {
                    if (!finish.await(20,TimeUnit.SECONDS)) throw new IllegalStateException("gate verification timeout");
                } catch(InterruptedException e) {Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            }));
            long late=allocated.get(20,TimeUnit.SECONDS);
            long early;
            try {
                early=tx.execute(s -> {
                    db.update(insert,author);
                    return db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                });
                assertThat(early).isGreaterThan(late);
                assertThat(reconciler.reconcile()).as("trigger protects raw INSERT").isFalse();
                n.data(n.send("/api/posts/"+early,"GET",null,null),200);
            } finally { finish.countDown(); }
            low.get(20,TimeUnit.SECONDS);
            assertThat(reconciler.reconcile()).isTrue();
            n.data(n.send("/api/posts/"+late,"GET",null,null),200);
            n.data(n.send("/api/posts/"+early,"GET",null,null),200);
            System.out.printf("POST_GATE lateId=%d earlyCommitId=%d deferred=true bothHTTP=200%n",late,early);
        }
    }
    private long version(JdbcTemplate db,long id) {
        return db.queryForObject("SELECT rank_version FROM community_post WHERE id=?",Long.class,id);
    }

    private void verifyPublicationDuringScan(Node n,String owner,Map<String,?> ordinary) throws Exception {
        var app=n.context.getApplicationContext();
        var ids=app.getBean(PostIdBloom.class);
        String root=ROOT+"post-writes:{bf:post:v2}";
        String meta=root+":meta";
        long before=Long.parseLong(n.redis.opsForHash().get(meta,"high").toString());
        var scanned=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        // Pause only the builder, after the real SELECT has opened its repeatable-read snapshot.
        doAnswer(call -> {
            Object rows=call.callRealMethod();
            if (Thread.currentThread().getName().equals("post-snapshot-test") && scanned.getCount()>0) {
                scanned.countDown();
                if (!release.await(20,TimeUnit.SECONDS)) throw new AssertionError("scan not resumed");
            }
            return rows;
        }).when(app.getBean(JdbcTemplate.class)).queryForList(
                eq("SELECT id FROM community_post WHERE id>? AND id<=? ORDER BY id LIMIT ?"),
                eq(Long.class),anyLong(),anyLong(),anyInt());
        try(var worker=Executors.newSingleThreadExecutor(Thread.ofPlatform().name("post-snapshot-test").factory())) {
            var rebuilding=worker.submit(ids::rebuild);
            long created;
            try {
                assertThat(scanned.await(20,TimeUnit.SECONDS)).as("first page read").isTrue();
                created=n.data(n.send("/api/posts","POST",ordinary,owner),200).path("id").asLong();
                assertThat(created).isGreaterThan(before);
                assertThat(n.data(n.send("/api/posts/"+created,"GET",null,null),200).path("id").asLong()).isEqualTo(created);
                assertThat(rebuilding.isDone()).as("HTTP publication and cold read completed before releasing the scan").isFalse();
            } finally { release.countDown(); }
            assertThat(rebuilding.get(20,TimeUnit.SECONDS)).isTrue();
            assertThat(n.redis.opsForHash().get(meta,"high")).isEqualTo(Long.toString(before));
            assertThat(ids.reconcile()).isTrue();
            assertThat(n.redis.opsForHash().get(meta,"high")).isEqualTo(Long.toString(created));
            String generation=n.redis.opsForHash().get(meta,"active").toString();
            assertThat(app.getBean(org.redisson.api.RedissonClient.class)
                .<Long>getBloomFilter(root+":gen:"+generation,org.redisson.client.codec.LongCodec.INSTANCE).contains(created)).isTrue();
            System.out.printf("POST_ONLINE_SCAN originalH=%d HTTPpublish=200 coldRead=200 scanStillPaused=true newPost=%d rebuildH=%d finalH=%d member=true%n",
                    before,created,before,created);
        }
    }
}
