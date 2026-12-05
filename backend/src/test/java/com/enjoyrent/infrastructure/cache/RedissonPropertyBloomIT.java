package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.catalog.cache.PropertyIdBloom;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.*;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.LongCodec;
import org.redisson.config.Config;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static com.enjoyrent.infrastructure.cache.PropertyBloomIndex.Decision.*;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Real classic Redisson objects and guarded scripts. The fixture supplies a deployment grant for this isolated primary. */
class RedissonPropertyBloomIT {
    private final String prefix = "enjoy-rent:test:redisson-bloom:" + UUID.randomUUID() + ":";
    private final String root = prefix + "{bf:property:v2}";
    private LettuceConnectionFactory connection;
    private RedissonClient client;
    private ControlledRedis redis;
    private CacheMasterFence fence;
    private CacheMasterFence.Permit grant;
    private RedissonPropertyBloom index;

    @BeforeEach void open() {
        String host = System.getProperty("test.redis.host", "127.0.0.1");
        int port = Integer.getInteger("test.redis.port", 16379);
        connection = new LettuceConnectionFactory(host, port);
        connection.afterPropertiesSet();
        redis = new ControlledRedis(connection);
        try (var direct = connection.getConnection()) {
            String identity = direct.serverCommands().info("server").getProperty("run_id");
            grant = new CacheMasterFence.Permit(identity, 0, "fixture");
        }
        var config = new Config().setThreads(2).setNettyThreads(2);
        config.useSingleServer().setAddress("redis://" + host + ":" + port).setConnectionMinimumIdleSize(1)
                .setConnectionPoolSize(4).setSubscriptionConnectionMinimumIdleSize(1);
        client = Redisson.create(config);
        fence = mock(CacheMasterFence.class);
        when(fence.current()).thenReturn(Optional.of(grant));
        index = new RedissonPropertyBloom(() -> client, fence, redis, prefix, 100_000, .01,
                Duration.ofMinutes(30), Duration.ofMinutes(10));
    }

    @AfterEach void close() {
        try {
            if (redis != null) {
                try (var keys = redis.scan(ScanOptions.scanOptions().match(prefix + "*").count(100).build())) {
                    while (keys.hasNext()) redis.delete(keys.next());
                }
            }
        } finally {
            if (client != null) client.shutdown();
            if (connection != null) connection.destroy();
        }
    }

    private String build(List<Long> ids, long high) {
        var p = index.plan();
        String generation = index.prepare(p);
        assertThat(generation).isNotNull();
        assertThat(index.batch(p, generation, ids)).isTrue();
        assertThat(index.publish(p, generation, high)).isTrue();
        return generation;
    }
    private String data(String generation) { return root + ":gen:" + generation; }

    @Test void legacyAndV2HaveIndependentCoverageAndRetiringLegacyLeavesThePublishedV2Intact() {
        String legacyRoot = prefix + "{bf:property}";
        var legacy = new RedisIdBloom(redis, legacyRoot, 64, 3);
        var plan = legacy.plan();
        var target = legacy.prepare(plan);
        assertThat(legacy.batch(plan, target, List.of(10L, 42L))).isTrue();
        assertThat(legacy.publish(plan, target, 42)).isTrue();
        assertThat(index.check(42)).isEqualTo(UNREADY);
        assertThat(legacy.check(42)).isEqualTo(POSSIBLE);
        build(List.of(10L, 42L, 48L), 48);
        assertThat(index.check(48)).isEqualTo(POSSIBLE);
        assertThat(legacy.check(48)).isEqualTo(OUTSIDE);
        String ticket = legacy.pauseForImport();
        assertThat(legacy.check(42)).isEqualTo(PAUSED);
        assertThat(redis.opsForHash().get(legacyRoot + ":meta", "epoch")).isEqualTo(ticket);
        assertThat(redis.hasKey(legacyRoot + ":live")).isFalse();
        assertThat(redis.hasKey(legacyRoot + ":stage")).isFalse();
        assertThat(index.plan().confirmedHigh()).isEqualTo(48);
        assertThat(index.check(42)).isEqualTo(POSSIBLE);
        System.out.println("RBF_MIGRATION v1H=42 v2H=48 oldPaused=true oldPairRemoved=true v2StillPossible=true");
    }

    @Test void pinnedLongCodecAgreesWithRedissonAndAnInFlightNegativeMustStillBelongToTheActiveGeneration() {
        long high = (1L << 53) + 3;
        var ids = List.of(1L, 42L, high - 2, high);
        String generation = build(ids, high);
        var nativeFilter = client.<Long>getBloomFilter(data(generation), LongCodec.INSTANCE);
        assertThat(nativeFilter.getSize()).isEqualTo(958505);
        assertThat(nativeFilter.getHashIterations()).isEqualTo(7);
        for (long id : ids) {
            assertThat(nativeFilter.contains(id)).isTrue();
            assertThat(index.check(id)).isEqualTo(POSSIBLE);
        }
        assertThat(index.check(high - 1)).isEqualTo(ABSENT);
        assertThat(index.check(high + 1)).isEqualTo(OUTSIDE);
        assertThat(index.confirmCreated(Long.MAX_VALUE)).isTrue();
        assertThat(nativeFilter.contains(Long.MAX_VALUE)).isTrue();
        redis.before = args -> {
            if (!"negative".equals(args[0])) return;
            redis.before = a -> {};
            build(ids, high);
        };
        assertThat(index.check(123)).isEqualTo(UNREADY);
        assertThat(index.check(123)).isEqualTo(ABSENT);
        System.out.printf("RBF_LAYOUT bits=%d hashes=%d verifiedLong=%d high=%d staleNegative=%s%n",
                nativeFilter.getSize(), nativeFilter.getHashIterations(), Long.MAX_VALUE, high, UNREADY);
    }

    @Test void missingConfigAndMissingThenRecreatedBitsCannotAcknowledgeOrExclude() {
        String generation = build(List.of(17L, 42L), 42);
        assertThat(redis.delete(data(generation))).isTrue();
        assertThat(index.confirmCreated(17)).isFalse();
        client.<Long>getBloomFilter(data(generation), LongCodec.INSTANCE).add(17L);
        assertThat(redis.hasKey(data(generation))).isTrue();
        assertThat(index.check(42)).isEqualTo(UNREADY);
        assertThat(index.confirmCreated(17)).isFalse();
        generation = build(List.of(17L, 42L), 42);
        assertThat(index.confirmCreated(17)).isTrue();
        assertThat(redis.delete(data(generation) + ":config")).isTrue();
        assertThat(index.check(42)).isEqualTo(UNREADY);
        assertThat(index.confirmCreated(42)).isFalse();
        generation = build(List.of(17L, 42L), 42);
        assertThat(index.check(42)).isEqualTo(POSSIBLE);
        assertThat(redis.hasKey(data(generation) + ":config")).isTrue();
        System.out.println("RBF_DAMAGE recreatedBits=UNREADY missingConfig=UNREADY corruptAcknowledgements=0 rebuiltMember=POSSIBLE");
    }

    @Test void leasesProgressOnlyOnNewBatchesAndStaleWorkCannotPublishOrDeleteCurrentState() {
        String active = build(List.of(42L), 42);
        var plan = index.plan();
        var old = index.prepare(plan);
        String lease = root + ":build-lease";
        redis.expire(lease, Duration.ofMinutes(1));
        assertThat(index.confirmCreated(55)).isTrue();
        assertThat(client.<Long>getBloomFilter(data(old), LongCodec.INSTANCE).contains(55L)).isTrue();
        assertThat(redis.getExpire(lease, SECONDS)).isBetween(1L, 60L);
        assertThat(index.batch(plan, old, List.of(42L))).isTrue();
        assertThat(redis.getExpire(lease, SECONDS)).isBetween(1700L, 1800L);
        redis.expire(lease, Duration.ofMinutes(1));
        assertThat(index.batch(plan, old, List.of(42L))).isTrue();
        assertThat(redis.getExpire(lease, SECONDS)).isBetween(1L, 60L);
        redis.delete(lease);
        var current = build(List.of(42L, 55L), 55);
        assertThat(index.publish(plan, old, 800)).isFalse();
        redis.opsForZSet().add(root + ":retired", old, 0);
        index.collectRetired();
        assertThat(redis.hasKey(data(old))).isFalse();
        assertThat(redis.hasKey(data(old) + ":config")).isFalse();
        assertThat(redis.hasKey(data(active))).isTrue();
        assertThat(redis.hasKey(data(current))).isTrue();
        when(fence.current()).thenReturn(Optional.of(new CacheMasterFence.Permit("0".repeat(40), 1, "wrong")));
        assertThat(index.check(7)).isEqualTo(UNREADY);
        when(fence.current()).thenReturn(Optional.of(new CacheMasterFence.Permit(grant.runId(), 2, "next")));
        assertThat(index.check(7)).isEqualTo(UNREADY);
        assertThat(index.plan().healthy()).isFalse();
        assertThat(index.publish(plan, old, 800)).isFalse();
        var pause = index.pauseForImport();
        assertThat(index.check(7)).isEqualTo(PAUSED);
        assertThat(index.resumeAfterImport("stale")).isFalse();
        assertThat(index.resumeAfterImport(pause)).isTrue();
        build(List.of(42L, 55L), 55);
        assertThat(index.check(7)).isEqualTo(ABSENT);
        System.out.println("RBF_LEASE delayedPublish=false retiredPairRemoved=true wrongMaster=UNREADY recoveryRequiresFreshBuild=true");
    }

    @Test void mysqlGateAllowsConcurrentAllocationDuringSnapshotAndDoesNotPublishPastAWaitingSmallId() throws Exception {
        try (var database = new WalletTestDatabase("migrate_property_id_gate.sql");
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var db = new JdbcTemplate(database.source());
            db.execute("CREATE TABLE rental_property(id BIGINT PRIMARY KEY AUTO_INCREMENT) ENGINE=InnoDB");
            var tx = new DataSourceTransactionManager(database.source());
            var write = new TransactionTemplate(tx);
            var service = new PropertyIdBloom(index, db, tx, PropertyIdBloom.Mode.ENFORCE, false, 60_000, 1);
            // Establish both physical sessions before timing the allocator and short NOWAIT transaction.
            long deadline = System.nanoTime() + SECONDS.toNanos(60);
            var pool = database.source().getHikariPoolMXBean();
            while (pool.getIdleConnections() < 2 && System.nanoTime() < deadline) Thread.sleep(100);
            assertThat(pool.getIdleConnections()).as("two ready MySQL sessions for the gate test").isGreaterThanOrEqualTo(2);
            long first = write.execute(s -> allocate(db));
            assertThat(service.reconcile()).isTrue();
            var held = new CompletableFuture<Long>();
            var commit = new CountDownLatch(1);
            var slow = workers.submit(() -> write.execute(s -> {
                long id = allocate(db);
                held.complete(id);
                await(commit);
                return id;
            }));
            long low = held.get(10, SECONDS);
            long early = write.execute(s -> allocate(db));
            try {
                assertThat(service.reconcile()).isFalse();
                assertThat(index.plan().confirmedHigh()).isEqualTo(first);
                assertThat(index.check(early)).isEqualTo(OUTSIDE);
            } finally { commit.countDown(); }
            assertThat(slow.get(10, SECONDS)).isEqualTo(low);
            var scanning = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            redis.before = args -> {
                if ("batch".equals(args[0])) {
                    redis.before = a -> {};
                    scanning.countDown();
                    await(resume);
                }
            };
            var scan = workers.submit(service::rebuild);
            long third;
            try {
                await(scanning);
                third = write.execute(s -> allocate(db));
                assertThat(index.check(third)).isEqualTo(OUTSIDE);
            } finally { resume.countDown(); }
            assertThat(scan.get(10, SECONDS)).isTrue();
            assertThat(index.plan().confirmedHigh()).isEqualTo(early);
            assertThat(index.check(third)).isEqualTo(OUTSIDE);
            assertThat(service.reconcile()).isTrue();
            assertThat(index.plan().confirmedHigh()).isEqualTo(third);
            for (long actual : List.of(first, low, early, third)) assertThat(index.check(actual)).isEqualTo(POSSIBLE);
            var shadow = new PropertyIdBloom(index, db, tx, PropertyIdBloom.Mode.SHADOW, false, 60_000, 1);
            shadow.observePrimary(low, true);
            assertThat(shadow.metrics().shadowCompared()).isEqualTo(1);
            assertThat(shadow.metrics().shadowFalseNegative()).isZero();
            System.out.printf("RBF_MYSQL firstH=%d held=%d committedEarly=%d builtH=%d concurrentlyCreated=%d finalH=%d conflicts=%d%n",
                    first, low, early, early, third, index.plan().confirmedHigh(), service.metrics().lockConflicts());
        }
    }

    private static long allocate(JdbcTemplate db) {
        db.queryForObject("SELECT resource_name FROM maintenance_gate WHERE resource_name='rental_property' FOR SHARE", String.class);
        db.update("INSERT INTO rental_property VALUES ()");
        return db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private static void await(CountDownLatch latch) {
        try { assertThat(latch.await(10, SECONDS)).isTrue(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }

    static class ControlledRedis extends StringRedisTemplate {
        volatile Consumer<Object[]> before = args -> {};
        ControlledRedis(LettuceConnectionFactory factory) { super(factory); }
        @Override public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            before.accept(args);
            return super.execute(script, keys, args);
        }
    }
}
