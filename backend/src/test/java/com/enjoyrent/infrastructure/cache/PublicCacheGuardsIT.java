package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.catalog.cache.PropertyPublicLoader;
import com.enjoyrent.catalog.cache.PropertyStatsLoader;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.redisson.api.RedissonClient;
import org.redisson.Redisson;
import org.redisson.config.Config;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static java.util.concurrent.TimeUnit.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证跨节点热点房源读取的并发保护。两台 HTTP 服务各用独立缓存客户端和锁对象，共用隔离 MySQL 库与真实 Redis。 */
class PublicCacheGuardsIT {
    @TempDir Path isolatedFiles;

    /** 启用两级缓存，保留房源正文和统计读取器的真实逻辑，允许测试控制回源进度。 */
    @TestPropertySource(properties="app.business-cache.mode=TWO_LEVEL")
    static abstract class Guarded extends NodeConfig {
        @MockitoSpyBean(name="property.public") PropertyPublicLoader content;
        @MockitoSpyBean(name="property.stats") PropertyStatsLoader stats;
    }
    /** 第一台服务，固定热点房源编号，启用未命中限流，并将本节点的回源并发上限设为二。 */
    @TestPropertySource(properties={"phase1.group=guards","phase1.node=A","app.business-cache.hot-ids=42",
            "app.business-cache.public-miss-limit-enabled=true","app.business-cache.max-fallback-loads=2"})
    static class First extends Guarded {}
    /** 第二台服务，使用相同热点和限流规则，独立计量回源并发并参与跨节点锁竞争。 */
    @TestPropertySource(properties={"phase1.group=guards","phase1.node=B","app.business-cache.hot-ids=42",
            "app.business-cache.public-miss-limit-enabled=true","app.business-cache.max-fallback-loads=2"})
    static class Second extends Guarded {}

    /** 对比首次和后续哨兵锁的获取与释放耗时。需在独立 JVM 中运行，以便区分协议初始化和稳定运行的开销。 */
    @Test
    @EnabledIfSystemProperty(named="test.guards.lock-probe", matches="true")
    void firstAndSubsequentSentinelLockCalls() throws Exception {
        var settings = new DataRedisProperties();
        var sentinel = new DataRedisProperties.Sentinel();
        sentinel.setMaster(System.getProperty("spring.data.redis.sentinel.master"));
        sentinel.setNodes(List.of(System.getProperty("spring.data.redis.sentinel.nodes").split(",")));
        sentinel.setPassword(System.getenv("SPRING_DATA_REDIS_SENTINEL_PASSWORD"));
        settings.setSentinel(sentinel);
        settings.setPassword(System.getenv("SPRING_DATA_REDIS_PASSWORD"));
        var client = new CacheRedisConfiguration().cacheRedissonClient(settings);
        String key = "enjoy-rent:test:lock-setup:"+UUID.randomUUID();
        try (var ack = Boolean.getBoolean("app.business-cache.replica-ack-enabled")
                ? new LockReplicaAck(() -> client, "enjoy-rent:test:lock-probe:") : null) {
            client.getKeys().countExists(key);
            for (int i=1; i<=4; i++) {
                long start = System.nanoTime();
                var lock = client.getLock(key);
                var acquire = lock.tryLockAsync(0, 8, SECONDS, -1L);
                if (ack != null) ack.watch(acquire);
                assertThat(acquire.get(5,SECONDS)).isTrue();
                double elapsed = ms(System.nanoTime()-start);
                long releasing = System.nanoTime();
                var release = lock.unlockAsync(-1L);
                if (ack != null) ack.watch(release);
                release.get(5,SECONDS);
                System.out.printf(Locale.ROOT,"GUARDS_FIRST_USE trial=%d acquire_ms=%.3f release_ms=%.3f%n",
                        i,elapsed,ms(System.nanoTime()-releasing));
            }
            if (ack != null) System.out.printf("GUARDS_REPLICA_ACK batches=%d failures=%d%n",ack.batches(),ack.failures());
        } finally { client.shutdown(); }
    }

    /** 用两台真实 HTTP 服务验证热点冷启动、并发上限和未命中限流，在独立 Redis 场景另验租约过期与进程退出。 */
    @Test void coldHotReadsCapacityRateAndLease() throws Exception {
        files = isolatedFiles;
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        pem("private", pair.getPrivate().getEncoded());
        pem("public", pair.getPublic().getEncoded());
        Files.write(files.resolve("owner.key"), new byte[32]);
        try (var db = new WalletTestDatabase("enjoy_rent_schema.sql","migrate_property_id_gate.sql",
                "create_property_stats_version.sql")) {
            database = db;
            try (var a = new Node(First.class); var b = new Node(Second.class)) {
                try {
                    boolean sentinel = Boolean.getBoolean("test.guards.sentinel");
                    String namespace = ROOT+"guards:";
                    if (sentinel) {
                        var fa = a.context.getApplicationContext().getBean(CacheMasterFence.class);
                        var fb = b.context.getApplicationContext().getBean(CacheMasterFence.class);
                        assertThat(fa.managed() && fb.managed()).isTrue();
                        until(() -> fa.current().isPresent() && fb.current().isPresent());
                        var grant = fa.current().orElseThrow();
                        assertThat(fb.current()).contains(grant);
                        namespace += "epoch:"+grant.token()+":";
                    }
                    String token = fixture(a);
                    until(() -> a.cache.subscriptionReady() && b.cache.subscriptionReady());
                    for (var node : List.of(a,b)) {
                        // Load client and DTO/JIT paths without reading the target entry.
                        client(node).getKeys().countExists(ROOT+"guards:warmup");
                        node.data(node.send("/api/properties/30","GET",null,null),200);
                    }
                    if (sentinel) {
                        assertThat(a.redis.hasKey(namespace+"property.public:30")).as(
                                "epoch warmup A=%s B=%s",a.cache.metrics(),b.cache.metrics()).isTrue();
                    }
                    cold(a,b,namespace);
                    capacity(a,b);
                    if (!sentinel) {
                        expiry(a,b,token);
                        holderExit(a,b,token);
                    }
                    rates(a,b,token);
                    if (sentinel) {
                        var first = a.context.getApplicationContext().getBean(PublicCacheGuards.class);
                        var second = b.context.getApplicationContext().getBean(PublicCacheGuards.class);
                        System.out.printf("GUARDS_REPLICA_ACK nodes=2 batches=%d failures=%d%n",
                                first.ackBatches()+second.ackBatches(), first.ackFailures()+second.ackFailures());
                    }
                } finally {
                    try (var keys = a.redis.scan(ScanOptions.scanOptions().match(ROOT+"*").count(100).build())) {
                        while (keys.hasNext()) a.redis.delete(keys.next());
                    }
                }
            }
        } finally { database = null; }
    }

    /** 取得指定节点的 Redisson 客户端，用其自身连接参与跨节点锁操作。 */
    private static RedissonClient client(Node n) {
        return n.context.getApplicationContext().getBean(RedissonClient.class);
    }
    /** 合计两个节点的同名缓存指标，用于判断一次并发请求是否引发重复回源。 */
    private static long metric(Node a, Node b, String name) {
        return a.cache.metrics().get(name) + b.cache.metrics().get(name);
    }

    /** 同时向两台服务发起一百次冷读，核对正文与版本各只查一次，记录响应分布并检查两类缓存的过期时间。 */
    private static void cold(Node a, Node b, String namespace) throws Exception {
        var go = new CountDownLatch(1);
        long content = metric(a,b,"sourceReads"), versions = metric(a,b,"versionReads");
        var statuses = new TreeMap<Integer,Integer>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = new ArrayList<Future<Integer>>();
            for (int i=0; i<100; i++) {
                var node = i%2==0 ? a : b;
                requests.add(pool.submit(() -> {
                    go.await();
                    return node.send(DETAIL,"GET",null,null).statusCode();
                }));
            }
            go.countDown();
            for (var request : requests) statuses.merge(request.get(),1,Integer::sum);
        }
        long actual = metric(a,b,"sourceReads")-content, inits = metric(a,b,"versionReads")-versions;
        String key = namespace+"property.public:42";
        long dataTtl = a.redis.getExpire(key, MILLISECONDS), versionTtl = a.redis.getExpire(key+":version", MILLISECONDS);
        System.out.printf("GUARDS_HOT requests=100 responses=%s content_selects=%d version_selects=%d data_pttl_ms=%d version_pttl_ms=%d locks=%d timeouts=%d acquire_timeouts=%d late_owners=%d fallbacks=%d%n",
                statuses,actual,inits,dataTtl,versionTtl,metric(a,b,"hotLocks"),metric(a,b,"hotTimeouts"),
                metric(a,b,"hotAcquireTimeouts"),metric(a,b,"lateHotLeases"),metric(a,b,"fallbacks"));
        if (inits == 0) {
            System.out.printf("GUARDS_NO_INIT nodeA=%s nodeB=%s%n",a.cache.metrics(),b.cache.metrics());
            for (var n : List.of(a,b,a,b)) {
                var lock = client(n).getLock(namespace+"timing-probe");
                long start = System.nanoTime();
                boolean acquired = lock.tryLock(0,8,SECONDS);
                System.out.printf(Locale.ROOT,"GUARDS_LOCK_PROBE acquired=%s ms=%.3f%n", acquired,ms(System.nanoTime()-start));
                if (acquired) lock.unlock();
            }
        }
        assertThat(actual).isOne();
        assertThat(inits).isOne();
        assertThat(statuses).containsKey(200).doesNotContainKeys(404,429,500);
        assertThat(dataTtl).isBetween(1L,45_000L);
        assertThat(versionTtl).isBetween(86_395_000L,108_000_000L);
    }

    /** 在每个节点各占用两条回源许可，确认正文与统计共享本节点上限，额外请求得到 503。 */
    private static void capacity(Node a, Node b) throws Exception {
        var entered = new CountDownLatch(4);
        var finish = new CountDownLatch(1);
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        org.mockito.stubbing.Answer<Object> hold = call -> {
            peak.accumulateAndGet(active.incrementAndGet(),Math::max);
            entered.countDown();
            try { assertThat(finish.await(40,SECONDS)).isTrue(); return call.callRealMethod(); }
            finally { active.decrementAndGet(); }
        };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var workers = new ArrayList<Future<?>>();
            var starting = new CountDownLatch(1);
            int nodeIndex = 0;
            for (var node : List.of(a,b)) {
                PropertyPublicLoader pub = AopTestUtils.getUltimateTargetObject(node.context.getApplicationContext().getBean("property.public"));
                PropertyStatsLoader stats = AopTestUtils.getUltimateTargetObject(node.context.getApplicationContext().getBean("property.stats"));
                int id = ++nodeIndex * 10;
                doAnswer(hold).when(pub).currentVersion(id);
                int statsId = nodeIndex==1 ? 30 : 42;
                doAnswer(hold).when(stats).currentVersion(statsId);
                workers.add(pool.submit(() -> { starting.await(); return node.send("/api/properties/"+id,"GET",null,null).statusCode(); }));
                workers.add(pool.submit(() -> { starting.await(); return node.send("/api/properties/"+statsId+"/social","GET",null,null).statusCode(); }));
            }
            starting.countDown();
            boolean allEntered;
            try {
                allEntered = entered.await(28,SECONDS);
                if (allEntered) {
                    for (var node : List.of(a,b)) {
                        assertThat(node.send("/api/properties/555555","GET",null,null).statusCode()).isEqualTo(503);
                    }
                }
            } finally { finish.countDown(); }
            for (var worker : workers) assertThat(worker.get()).isEqualTo(200);
            assertThat(allEntered).as("entered=%d A=%s B=%s", 4-entered.getCount(), a.cache.metrics(), b.cache.metrics()).isTrue();
        }
        assertThat(peak.get()).isEqualTo(4);
        System.out.printf("GUARDS_CAPACITY nodes=2 per_node=2 aggregate_peak=%d extra_http_requests=503,503%n",peak.get());
    }

    /** 让原持锁者在编码时超过租期，确认它不能回填已下架房源或释放后来者持有的锁。 */
    private static void expiry(Node a, Node b, String token) throws Exception {
        String data = ROOT+"guards:property.public:42";
        String lockKey = ROOT+"guards:load-lock:property.public:42";
        String publish = "/api/owner/properties/42/publication";
        // Invalidate warmed L1s and force work on the next GET.
        a.data(a.send(publish,"PUT",Map.of("version",17,"published",false),token),200);
        a.data(a.send(publish,"PUT",Map.of("version",18,"published",true),token),200);
        until(() -> b.cache.localVersion("property.public",42)==19);
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        PropertyPublicLoader loader = AopTestUtils.getUltimateTargetObject(a.context.getApplicationContext().getBean("property.public"));
        doAnswer(call -> {
            entered.countDown();
            assertThat(resume.await(18,SECONDS)).isTrue();
            return call.callRealMethod();
        }).when(loader).encode(any());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var delayed = pool.submit(() -> a.cache.get("property.public:42"));
            try {
                assertThat(entered.await(5,SECONDS)).isTrue();
                long start = System.nanoTime();
                int waiting = b.send(DETAIL,"GET",null,null).statusCode();
                double elapsed = ms(System.nanoTime()-start);
                assertThat(waiting).isEqualTo(503);
                var successor = client(b).getLock(lockKey);
                assertThat(successor.tryLock(10,8,SECONDS)).isTrue();
                try {
                    b.data(b.send(publish,"PUT",Map.of("version",19,"published",false),token),200);
                    until(() -> a.cache.localVersion("property.public",42)==20);
                    resume.countDown();
                    assertThatThrownBy(() -> delayed.get(3,SECONDS)).hasRootCauseInstanceOf(ResponseStatusException.class);
                    assertThat(successor.isHeldByCurrentThread()).isTrue();
                    assertThat(b.redis.hasKey(data)).isFalse();
                    assertThat(b.redis.opsForValue().get(data+":version")).isEqualTo("20");
                    System.out.printf(Locale.ROOT,"GUARDS_EXPIRED_LEASE waiter_http=%d waiter_roundtrip_ms=%.1f new_lock_intact=true version=20 stale_fill=false%n",waiting,elapsed);
                } finally { successor.unlock(); }
            } finally { resume.countDown(); }
        }
        for (var n : List.of(a,b)) n.data(n.send(DETAIL,"GET",null,null),404);
        assertThat(metric(a,b,"lockReleaseFailures")).isPositive();
    }

    /** 跨节点交替访问不存在的房源，分别核对匿名 IP 和登录账号的限额及超限后的 429 响应。 */
    private static void rates(Node a, Node b, String token) throws Exception {
        for (var login : Arrays.asList((String)null, token)) {
            boolean authenticated = login != null;
            int cap = authenticated ? 120 : 60;
            int served = 0;
            for (int i=0; i<=cap; i++) {
                int status = (i%2==0 ? a : b).send("/api/properties/"+(100000L+i),"GET",null,login).statusCode();
                if (status==429) break;
                assertThat(status).isEqualTo(404);
                served++;
            }
            assertThat(served).isBetween(cap-12,cap);
            assertThat(a.send("/api/properties/999999","GET",null,login).statusCode()).isEqualTo(429);
            System.out.printf("GUARDS_RATE caller=%s cap=%d remaining_404=%d overflow=429%n",
                    authenticated?"account":"ip",cap,served);
        }
    }

    /** 在独立 JVM 模拟持锁进程突发退出，保留锁键供主测试观察租约到期后的恢复。 */
    public static final class CrashingOwner {
        /** 取得八秒租约后输出就绪标记并终止当前测试进程，刻意不执行解锁。 */
        public static void main(String[] args) throws Exception {
            Config config = new Config();
            config.useSingleServer().setAddress(args[0]).setConnectionMinimumIdleSize(1);
            var lock = Redisson.create(config).getLock(args[1]);
            if (!lock.tryLock(0,8,SECONDS)) throw new IllegalStateException("isolated test lock already held");
            System.out.println("HELD_AND_EXITING");
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    /** 启动独立持锁进程并等待它退出，核对租约剩余时间以及到期前后的 503 和 200 响应。 */
    private void holderExit(Node a, Node b, String token) throws Exception {
        a.data(a.send("/api/owner/properties/42/publication","PUT",Map.of("version",20,"published",true),token),200);
        until(() -> b.cache.localVersion("property.public",42)==21);
        String lock = ROOT+"guards:load-lock:property.public:42";
        String address = "redis://" + System.getProperty("test.redis.host","127.0.0.1") + ":"
                + Integer.getInteger("test.redis.port",16379);
        Path log = isolatedFiles.resolve("crashed-lock-owner.log");
        Path args = isolatedFiles.resolve("lock-owner.args");
        String classpath = System.getProperty("surefire.test.class.path",System.getProperty("java.class.path"))
                .replace('\\','/');
        var nativeEncoding = java.nio.charset.Charset.forName(System.getProperty("native.encoding","UTF-8"));
        Files.writeString(args, "-cp\n\"" + classpath + "\"\n" + CrashingOwner.class.getName() + "\n" + address + "\n" + lock + "\n", nativeEncoding);
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "@"+args).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try { assertThat(process.waitFor(20,SECONDS)).isTrue(); }
        finally { if(process.isAlive()) process.destroyForcibly(); }
        assertThat(new String(Files.readAllBytes(log), nativeEncoding)).contains("HELD_AND_EXITING");
        long remaining = b.redis.getExpire(lock,MILLISECONDS);
        assertThat(remaining).isBetween(1L,8_000L);
        b.data(b.send(DETAIL,"GET",null,null),503);
        until(() -> !b.redis.hasKey(lock));
        b.data(b.send(DETAIL,"GET",null,null),200);
        System.out.printf("GUARDS_OWNER_EXIT process_exit=%d remaining_lease_ms=%d before_expiry=503 after_expiry=200%n",
                process.exitValue(),remaining);
    }
}
