package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.infrastructure.cache.VersionedCacheLoader.Snapshot;
import io.lettuce.core.resource.DefaultClientResources;
import io.lettuce.core.resource.NettyCustomizer;
import io.netty.channel.Channel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Two independently subscribed processes' cache components, real Redis scripts and a controllable primary snapshot. */
class VersionedCacheRedisIT {
    private static final String REGION = "property.public";
    private static final String KEY = REGION + ":42";
    private final String prefix = "enjoy-rent:test:versioned:" + UUID.randomUUID() + ":";
    private final String data = prefix + KEY, marker = data + ":version";
    private final AtomicReference<Snapshot<String>> primary = new AtomicReference<>(new Snapshot<>(17, "published-17"));
    private final Loader loaderA = new Loader(), loaderB = new Loader();
    private final IsolatedSockets bSockets = new IsolatedSockets();
    private DefaultClientResources resourcesB;
    private LettuceConnectionFactory factoryA, factoryB;
    private StringRedisTemplate redis;
    private BusinessCache a, b;

    @BeforeEach
    void start() throws Exception {
        var server = new RedisStandaloneConfiguration(System.getProperty("test.redis.host", "127.0.0.1"),
                Integer.getInteger("test.redis.port", 16379));
        factoryA = new LettuceConnectionFactory(server);
        factoryA.afterPropertiesSet();
        resourcesB = DefaultClientResources.builder().nettyCustomizer(bSockets).build();
        var client = LettuceClientConfiguration.builder().clientResources(resourcesB).build();
        factoryB = new LettuceConnectionFactory(server, client);
        factoryB.afterPropertiesSet();
        redis = new StringRedisTemplate(factoryA);
        a = node(redis, loaderA);
        b = node(new StringRedisTemplate(factoryB), loaderB);
        a.startSubscription();
        b.startSubscription();
        await(() -> a.subscriptionReady() && b.subscriptionReady());
    }

    private BusinessCache node(StringRedisTemplate template, Loader loader) {
        return new BusinessCache(Map.of(), Map.of(REGION, loader), template, prefix, 4, BusinessCache.Mode.TWO_LEVEL);
    }

    @AfterEach
    void close() {
        try {
            if (a != null) a.close();
            if (b != null) b.close();
            if (redis != null) redis.delete(List.of(data, marker));
        } finally {
            if (factoryA != null) factoryA.destroy();
            if (factoryB != null) factoryB.destroy();
            if (resourcesB != null) resourcesB.shutdown(0, 2, SECONDS).syncUninterruptibly();
        }
    }

    @Test
    void isolatedWriterCanInvalidateItsLastPhysicalMasterAndRepairUnderNextGrant() throws Exception {
        String runId;
        try (var connection = factoryA.getConnection()) {
            runId = connection.serverCommands().info("server").getProperty("run_id");
        }
        var first = new CacheMasterFence.Permit(runId,1,"first");
        var next = new CacheMasterFence.Permit(runId,1,"second");
        var writerGrant = new AtomicReference<>(java.util.Optional.of(first));
        var readerGrant = new AtomicReference<>(java.util.Optional.of(first));
        var writer = mock(CacheMasterFence.class);
        var reader = mock(CacheMasterFence.class);
        when(writer.managed()).thenReturn(true);
        when(reader.managed()).thenReturn(true);
        when(writer.current()).thenAnswer(call -> writerGrant.get());
        when(reader.current()).thenAnswer(call -> readerGrant.get());
        a.configureProtection(null,writer,false);
        b.configureProtection(null,reader,false);
        String oldKey = prefix+"epoch:"+first.token()+":"+KEY;
        String newKey = prefix+"epoch:"+next.token()+":"+KEY;
        try {
            assertThat(a.get(KEY)).isEqualTo("published-17");
            assertThat(b.get(KEY)).isEqualTo("published-17");
            writerGrant.set(java.util.Optional.empty());
            primary.set(new Snapshot<>(18,null));
            a.invalidateAfterCommit(KEY,18);
            await(() -> b.localVersion(REGION,42)==18);
            assertThat(redis.hasKey(oldKey)).isFalse();
            assertThat(b.get(KEY)).isNull();
            writerGrant.set(java.util.Optional.of(next));
            readerGrant.set(java.util.Optional.of(next));
            await(() -> "18".equals(redis.opsForValue().get(newKey+":version")));
            assertThat(a.get(KEY)).isNull();
            assertThat(b.get(KEY)).isNull();
        } finally { redis.delete(List.of(oldKey,oldKey+":version",newKey,newKey+":version")); }
    }

    @Test
    void versionTtlAndLegacyRepairNeverExtendAnExistingDeadline() throws Exception {
        assertThat(a.get(KEY)).isEqualTo("published-17");
        long initialized = redis.getExpire(marker, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertThat(initialized).isBetween(86_399_000L,108_000_000L);
        redis.expire(marker, Duration.ofMinutes(5));
        b.invalidateAfterCommit(KEY,16);
        assertThat(redis.getExpire(marker, java.util.concurrent.TimeUnit.SECONDS)).isBetween(295L,300L);
        String scriptPath = "infra/scripts/repair-cache-ttl-page.lua";
        Path path = Files.exists(Path.of(scriptPath)) ? Path.of(scriptPath) : Path.of("..",scriptPath);
        var script = new org.springframework.data.redis.core.script.DefaultRedisScript<List>(
                Files.readString(path),List.class);
        String oldMarker = prefix+"property.stats:7:version", oldValue = prefix+"property.stats:7";
        String oldRate = prefix+"limit:public-miss:fixture";
        try {
            redis.opsForValue().set(oldMarker,"17");
            redis.opsForHash().put(oldValue,"likes","1");
            redis.opsForValue().set(oldRate,"5");
            String cursor = "0";
            do {
                List<?> result = redis.execute(script,List.of(),prefix,cursor,"business");
                cursor = result.getFirst().toString();
            } while (!cursor.equals("0"));
            assertThat(redis.getExpire(oldMarker,java.util.concurrent.TimeUnit.MILLISECONDS)).isBetween(86_399_000L,108_000_000L);
            assertThat(redis.hasKey(oldValue)).isFalse();
            assertThat(redis.getExpire(oldRate)).isBetween(58L,60L);
            assertThat(redis.opsForValue().get(oldRate)).isEqualTo("5");
            assertThat(redis.getExpire(marker)).isBetween(295L,300L);
        } finally { redis.delete(List.of(oldValue,oldMarker,oldRate)); }
    }

    @Test
    void lateDatabaseFillAndLateRedisHitCannotRestoreUnpublishedValues() throws Exception {
        redis.opsForValue().set(marker, "17");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            loaderB.onLoad = new Pause();
            var oldDb = pool.submit(() -> b.get(KEY));
            loaderB.onLoad.waitUntilEntered();
            try {
                primary.set(new Snapshot<>(18, null));
                a.invalidateAfterCommit(KEY, 18);
                await(() -> b.localVersion(REGION, 42) == 18);
            } finally { loaderB.onLoad.release(); }
            assertThat(oldDb.get(5, SECONDS)).isNull();
            assertThat(redis.hasKey(data)).isFalse();
            assertThat(redis.opsForValue().get(marker)).isEqualTo("18");

            primary.set(new Snapshot<>(19, "published-19"));
            a.invalidateAfterCommit(KEY, 19);
            assertThat(a.get(KEY)).isEqualTo("published-19");
            await(() -> b.localVersion(REGION, 42) == 19);
            loaderB.onDecode = new Pause();
            var oldL2 = pool.submit(() -> b.get(KEY));
            loaderB.onDecode.waitUntilEntered();
            try {
                primary.set(new Snapshot<>(20, null));
                a.invalidateAfterCommit(KEY, 20);
                await(() -> b.localVersion(REGION, 42) == 20);
            } finally { loaderB.onDecode.release(); }
            assertThat(oldL2.get(5, SECONDS)).isNull();
            assertThat(b.metrics().get("conflicts")).isGreaterThanOrEqualTo(2L);
            assertThat(redis.hasKey(data)).isFalse();

            primary.set(new Snapshot<>(21, "republished"));
            a.invalidateAfterCommit(KEY, 21);
            await(() -> b.localVersion(REGION, 42) == 21);
            assertThat(a.get(KEY)).isEqualTo("republished");
            assertThat(b.get(KEY)).isEqualTo("republished");
            long before = b.metrics().get("l1Hits");
            redis.convertAndSend(prefix + "invalidate", KEY + ":18");
            redis.convertAndSend(prefix + "invalidate", REGION + ":43:1"); // Ordered acknowledgement.
            await(() -> b.localVersion(REGION, 43) == 1);
            assertThat(b.get(KEY)).isEqualTo("republished");
            assertThat(b.metrics().get("l1Hits")).isEqualTo(before + 1);
        }
    }

    @Test
    void missingMarkerInitializationCannotOverwriteAnInterveningCommit() throws Exception {
        redis.opsForValue().set(data, "orphaned value must never be decoded");
        loaderB.onVersion = new Pause();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var old = pool.submit(() -> b.get(KEY));
            loaderB.onVersion.waitUntilEntered();
            try {
                primary.set(new Snapshot<>(18, "new contents"));
                a.invalidateAfterCommit(KEY, 18);
                assertThat(a.get(KEY)).isEqualTo("new contents");
                await(() -> b.localVersion(REGION, 42) == 18);
            } finally { loaderB.onVersion.release(); }
            assertThat(old.get(5, SECONDS)).isEqualTo("new contents");
            assertThat(redis.opsForValue().get(marker)).isEqualTo("18");
            assertThat(loaderB.loads.get()).isZero();
            assertThat(redis.opsForValue().get(data)).contains("new contents");
        }
    }

    @Test
    void resubscriptionClearsMissedValuesAndDetachesInFlightEntriesEvenAtTheSameVersion() throws Exception {
        assertThat(a.get(KEY)).isEqualTo("published-17");
        loaderB.onDecode = new Pause();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = pool.submit(() -> b.get(KEY));
            loaderB.onDecode.waitUntilEntered();
            try {
                b.close();
                b.startSubscription();
                await(b::subscriptionReady);
                assertThat(b.get(KEY)).isEqualTo("published-17");
            } finally { loaderB.onDecode.release(); }
            assertThat(running.get(5, SECONDS)).isEqualTo("published-17");
            assertThat(b.metrics().get("conflicts")).isPositive();
        }
        b.close();
        assertThat(b.get(KEY)).isEqualTo("published-17");
        primary.set(new Snapshot<>(18, null));
        a.invalidateAfterCommit(KEY, 18);
        assertThat(b.get(KEY)).isEqualTo("published-17"); // Missed broadcast while disconnected.
        b.startSubscription();
        await(b::subscriptionReady);
        assertThat(b.get(KEY)).isNull();
    }

    @Test
    void socketReconnectClearsMessagesMissedWhileTheSubscriberWasOffline() throws Exception {
        assertThat(b.get(KEY)).isEqualTo("published-17");
        bSockets.disconnect();
        try {
            primary.set(new Snapshot<>(18, null));
            a.invalidateAfterCommit(KEY, 18);
            assertThat(b.get(KEY)).isEqualTo("published-17");
        } finally { bSockets.recover(); }
        await(() -> b.localVersion(REGION, 42) == -1);
        assertThat(b.get(KEY)).isNull();
    }

    @Test
    void losingTheWatchedSocketCannotOverwriteACommitOnReconnection() throws Exception {
        loaderB.onVersion = new Pause();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(() -> b.get(KEY));
            loaderB.onVersion.waitUntilEntered();
            bSockets.disconnect();
            try {
                primary.set(new Snapshot<>(18, "new contents"));
                a.invalidateAfterCommit(KEY, 18);
                assertThat(a.get(KEY)).isEqualTo("new contents");
            } finally {
                bSockets.recover();
                loaderB.onVersion.release();
            }
            assertThat(pending.get(5, SECONDS)).isEqualTo("new contents");
            assertThat(redis.opsForValue().get(marker)).isEqualTo("18");
            assertThat(redis.opsForValue().get(data)).contains("new contents");
        }
    }

    @Test
    void directDatabaseReaderStillInvalidatesCachedPeersWhenWriting() throws Exception {
        assertThat(b.get(KEY)).isEqualTo("published-17");
        try (var direct = new BusinessCache(Map.of(), Map.of(REGION, loaderA), redis, prefix, 4,
                BusinessCache.Mode.DIRECT)) {
            primary.set(new Snapshot<>(18, null));
            assertThat(direct.get(KEY)).isNull();
            assertThat(direct.metrics().get("redisCommands")).isZero();
            direct.invalidateAfterCommit(KEY, 18);
            await(() -> b.localVersion(REGION, 42) == 18);
            assertThat(b.get(KEY)).isNull();
        }
    }

    @Test
    void concurrentColdReadersShareOnePrimarySnapshot() throws Exception {
        redis.opsForValue().set(marker, "17");
        loaderB.onLoad = new Pause();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<java.util.concurrent.Future<Object>>();
            for (int i = 0; i < 24; i++) futures.add(pool.submit(() -> b.get(KEY)));
            loaderB.onLoad.waitUntilEntered();
            try { await(() -> b.metrics().get("requests") == 24); }
            finally { loaderB.onLoad.release(); }
            for (var result : futures) assertThat(result.get(5, SECONDS)).isEqualTo("published-17");
        }
        assertThat(loaderB.loads.get()).isOne();
        assertThat(b.metrics().get("l2Reads")).isOne();
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + SECONDS.toNanos(8);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static final class Pause {
        private final CountDownLatch entered = new CountDownLatch(1), released = new CountDownLatch(1);
        private final AtomicBoolean used = new AtomicBoolean();
        void run() {
            if (!used.compareAndSet(false, true)) return;
            entered.countDown();
            try { assertThat(released.await(12, SECONDS)).isTrue(); }
            catch (InterruptedException interrupted) { throw new IllegalStateException(interrupted); }
        }
        void waitUntilEntered() throws InterruptedException { assertThat(entered.await(5, SECONDS)).isTrue(); }
        void release() { released.countDown(); }
    }

    private record Content(long version, String title) {}

    /** Only close sockets opened by this test's B client, including any reconnect attempts during the gap. */
    private static final class IsolatedSockets implements NettyCustomizer {
        private final Set<Channel> channels = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean offline = new AtomicBoolean();

        @Override public void afterChannelInitialized(Channel channel) {
            channels.add(channel);
            channel.closeFuture().addListener(done -> channels.remove(channel));
            if (offline.get()) channel.close();
        }

        void disconnect() {
            offline.set(true);
            for (var channel : List.copyOf(channels)) channel.close().syncUninterruptibly();
        }

        void recover() { offline.set(false); }
    }

    private final class Loader implements VersionedCacheLoader<String> {
        private final JsonMapper mapper = JsonMapper.builder().build();
        private final AtomicInteger loads = new AtomicInteger();
        volatile Pause onLoad, onDecode, onVersion;
        @Override public Long currentVersion(long id) {
            long version = primary.get().version();
            if (onVersion != null) onVersion.run();
            return version;
        }
        @Override public Snapshot<String> load(long id) {
            loads.incrementAndGet();
            var row = primary.get();
            if (onLoad != null) onLoad.run();
            return row;
        }
        @Override public Duration localTtl() { return Duration.ofMinutes(1); }
        @Override public long maximumWeight() { return 100; }
        @Override public Duration redisTtl() { return Duration.ofMinutes(3); }
        @Override public List<String> encode(Snapshot<String> entry) {
            return List.of(mapper.writeValueAsString(new Content(entry.version(), entry.value())));
        }
        @Override public Snapshot<String> decode(long id, List<String> fields) {
            var content = mapper.readValue(fields.getFirst(), Content.class);
            if (onDecode != null) onDecode.run();
            return new Snapshot<>(content.version(), content.title());
        }
    }
}
