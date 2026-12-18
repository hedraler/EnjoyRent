package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.identity.service.LoginSessionStore;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;

/** 验证 Redis 选主与重新授权期间两个 HTTP 节点的缓存、布隆过滤器和登录行为。演练会终止当前主节点，只能使用 Test-SentinelTopology.py 创建的一次性集群。 */
@EnabledIfSystemProperty(named="test.sentinel.state", matches=".+")
class CacheSentinelHttpIT {
    @TempDir Path work;
    static Path state, manifest;
    static String endpoints, host;

    /** 两台应用共享哨兵组和主节点许可，启用两级缓存与房源布隆过滤器，并关闭房源事件消费以单独观察故障恢复。 */
    @TestPropertySource(properties={"phase1.group=crash", "spring.data.redis.sentinel.master=enjoy-cache",
            "app.business-cache.mode=TWO_LEVEL", "app.cache.property-bloom.mode=ENFORCE", "app.cache.property-events.enabled=false",
            "app.business-cache.max-fallback-loads=2"})
    abstract static class Config extends NodeConfig {
        /** 注入本轮隔离哨兵地址和许可文件，按测试环境配置数据节点与哨兵的认证信息。 */
        @DynamicPropertySource static void sentinel(DynamicPropertyRegistry r) {
            r.add("spring.data.redis.sentinel.nodes", () -> endpoints);
            r.add("app.cache.topology.manifest", () -> manifest.toString());
            if (System.getenv("REDIS_SIM_PASSWORD") != null) {
                r.add("spring.data.redis.password", () -> Objects.requireNonNull(System.getenv("REDIS_SIM_PASSWORD")));
                r.add("spring.data.redis.sentinel.password", () -> Objects.requireNonNull(System.getenv("REDIS_SIM_PASSWORD")));
            }
        }
    }
    /** 首个应用节点，负责建立登录和房源缓存，并发起下架、会话撤销与过滤器重建。 */
    @TestPropertySource(properties="phase1.node=one") static class One extends Config {}
    /** 第二个应用节点，用独立连接检查前一节点写入的数据和失效结果。 */
    @TestPropertySource(properties="phase1.node=two") static class Two extends Config {}

    /** 核实临时目录与本机拓扑，为两个节点准备临时密钥和独立数据库，再执行断主演练。 */
    @Test void crashReconnectBeforeGrantAndRebuild() throws Exception {
        state = Path.of(System.getProperty("test.sentinel.state")).toAbsolutePath().normalize();
        var topology = JsonMapper.builder().build().readTree(state.toFile());
        Path ensemble = Path.of(topology.path("root").asText()).toRealPath();
        assertThat(ensemble.getParent()).isEqualTo(Path.of(System.getProperty("java.io.tmpdir")).toRealPath());
        assertThat(ensemble.getFileName().toString()).startsWith("enjoy-sentinel-");
        host = topology.path("host").asText("127.0.0.1");
        assertThat(host).isEqualTo("127.0.0.1");
        endpoints = topology.path("sentinels").valueStream().map(n -> host + ":" + n.asInt())
                .collect(Collectors.joining(","));
        manifest = ensemble.resolve("permit.properties");
        files = work;
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        pem("private", pair.getPrivate().getEncoded());
        pem("public", pair.getPublic().getEncoded());
        Files.write(files.resolve("owner.key"), new byte[32]);
        try (var isolated = new WalletTestDatabase("enjoy_rent_schema.sql","migrate_property_id_gate.sql")) {
            database = isolated;
            try (var a = new Node(One.class); var b = new Node(Two.class)) {
                checkFailover(a, b);
            }
        } finally { database = null; }
    }

    /** 在下架和撤销登录后模拟含有旧副本的选主。验证授权前回源、授权后隔离旧会话与重新构建过滤器，并确认恢复原许可文件不能解除撤销状态。 */
    private void checkFailover(Node a, Node b) throws Exception {
        var fenceA = a.context.getApplicationContext().getBean(CacheMasterFence.class);
        var fenceB = b.context.getApplicationContext().getBean(CacheMasterFence.class);
        var redA = a.context.getApplicationContext().getBean(RedissonClient.class);
        var redB = b.context.getApplicationContext().getBean(RedissonClient.class);
        await(() -> fenceA.current().isPresent() && fenceB.current().isPresent());
        var old = fenceA.current().orElseThrow();
        assertThat(fenceB.current()).contains(old);
        assertPermitHealth(a, true);
        assertPermitHealth(b, true);
        String bridge = ROOT + "cross-client";
        redA.getBucket(bridge, StringCodec.INSTANCE).set("A", Duration.ofMinutes(2));
        assertThat(b.redis.opsForValue().get(bridge)).isEqualTo("A");
        a.redis.opsForValue().set(bridge,"B",Duration.ofMinutes(2));
        assertThat(redB.getBucket(bridge,StringCodec.INSTANCE).get()).isEqualTo("B");
        String ownerToken = fixture(a);
        var claim = a.json.readTree(Base64.getUrlDecoder().decode(ownerToken.split("\\.")[1]));
        String sid = claim.path("sid").asText();
        assertThat(sid).isNotBlank();
        String sessionKey = ROOT + "auth:" + old.token() + ":login:{" + sid + "}";
        var restoreSession = a.redis.opsForHash().entries(sessionKey);
        assertThat(restoreSession).containsKeys("uid","refresh");
        assertThat(a.bloom.reconcile()).isTrue();
        assertThat(b.bloom.definitelyAbsent(41)).isTrue();
        assertThat(a.detail()).isEqualTo(b.detail());
        String oldContent = ROOT + "crash:epoch:" + old.token() + ":property.public:42";
        String restoreContent = a.redis.opsForValue().get(oldContent);
        assertThat(restoreContent).as("old L2 before crash A=%s B=%s current=%s",a.cache.metrics(),
                b.cache.metrics(),fenceA.current()).isNotBlank();
        a.data(a.send("/api/owner/properties/42/publication","PUT",
                Map.of("version",17,"published",false),ownerToken),200);
        for (Node n : List.of(a,b)) n.data(n.send(DETAIL,"GET",null,null),404);
        long newId = PropertyBloomHttpComparison.importAfterScan(a);
        String newPath = "/api/properties/" + newId;
        assertThat(newId).isGreaterThan(42);
        a.context.getApplicationContext().getBean(LoginSessionStore.class).revoke(sid);
        b.data(b.send("/api/me","GET",null,ownerToken),401);
        // Reproduce a self-consistent stale replica image after the real hide/revoke commits are verified.
        a.redis.opsForValue().set(oldContent,restoreContent,Duration.ofMinutes(2));
        a.redis.opsForValue().set(oldContent + ":version","17",Duration.ofMinutes(2));
        a.redis.opsForHash().putAll(sessionKey,restoreSession);
        a.redis.expire(sessionKey,Duration.ofMinutes(2));
        runEnsemble("replicated");
        String failover = runEnsemble("crash");
        await(() -> {
            a.redis.opsForValue().set(bridge,"new-primary",Duration.ofMinutes(2));
            return "new-primary".equals(redB.getBucket(bridge,StringCodec.INSTANCE).get());
        });
        assertThat(b.redis.hasKey(oldContent)).isTrue();
        assertThat(b.redis.hasKey(sessionKey)).isTrue();
        for (Node n : List.of(a,b)) {
            assertThat(n.context.getApplicationContext().getBean(CacheMasterFence.class).current()).isEmpty();
            assertPermitHealth(n, false);
            long before = n.sql.statements.sum();
            n.data(n.send(DETAIL,"GET",null,null),404);
            n.data(n.send(newPath,"GET",null,null),200);
            assertThat(n.sql.statements.sum()-before).isPositive();
            assertThat(n.bloom.definitelyAbsent(41)).isFalse();
            n.data(n.send("/api/me","GET",null,ownerToken),503);
        }
        runEnsemble("authorize");
        await(() -> fenceA.current().isPresent() && fenceB.current().isPresent());
        var fresh = fenceB.current().orElseThrow();
        assertThat(fresh.runId()).isNotEqualTo(old.runId());
        assertThat(fresh.configEpoch()).isGreaterThan(old.configEpoch());
        assertThat(fresh.recoveryId()).isNotEqualTo(old.recoveryId());
        assertThat(fenceA.current()).contains(fresh);
        assertPermitHealth(a, true);
        assertPermitHealth(b, true);
        assertThat(b.bloom.definitelyAbsent(41)).isFalse();
        assertThat(a.bloom.reconcile()).isTrue();
        assertThat(b.bloom.definitelyAbsent(41)).isTrue();
        for (Node n : List.of(a,b)) {
            n.data(n.send(DETAIL,"GET",null,null),404);
            n.data(n.send(newPath,"GET",null,null),200);
            n.data(n.send("/api/me","GET",null,ownerToken),401);
        }
        var credentials = Map.of("username","phase1_owner","password","FixtureRent123!");
        String newToken = a.data(a.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
        b.data(b.send("/api/me","GET",null,newToken),200);

        // Losing the permit on the same physical primary must not re-enable an old namespace.
        byte[] same = Files.readAllBytes(manifest);
        Files.delete(manifest);
        assertThat(fenceA.current()).isEmpty();
        Files.write(manifest,same);
        assertThat(fenceA.current()).isEmpty();
        assertPermitHealth(a, false);
        a.data(a.send("/api/me","GET",null,newToken),503);
        runEnsemble("authorize");
        await(() -> fenceA.current().isPresent() && fenceB.current().isPresent());
        assertPermitHealth(a, true);
        assertPermitHealth(b, true);
        a.data(a.send("/api/me","GET",null,newToken),401);
        System.out.printf("SENTINEL_HTTP nodes=2 failover=%s old_epoch=%d new_epoch=%d hidden=404 new_id=%d new_http=200 old_login_untrusted=503 old_login_after=401 new_login=200 stale_copy_present=true same_grant_latched=true%n",
                failover,old.configEpoch(),fresh.configEpoch(),newId);
    }

    /** Redis 连通但许可失效时健康组必须拒绝就绪，恢复后仍只公开各组件状态。 */
    private static void assertPermitHealth(Node node, boolean permitted) throws Exception {
        var response = node.send("/actuator/health/infra", "GET", null, null);
        assertThat(response.statusCode()).isEqualTo(permitted ? 200 : 503);
        var health = node.json.readTree(response.body());
        assertThat(health.path("status").asString()).isEqualTo(permitted ? "UP" : "DOWN");
        assertThat(health.at("/components/db/status").asString()).isEqualTo("UP");
        assertThat(health.at("/components/redis/status").asString()).isEqualTo("UP");
        var permit = health.at("/components/cachePermit");
        assertThat(permit.propertyNames()).containsExactly("status");
        assertThat(permit.path("status").asString()).isEqualTo(permitted ? "UP" : "DOWN");
    }

    /** 向本轮临时集群管理脚本发送指定操作，限制等待时间并检查进程退出码。 */
    private static String runEnsemble(String action) throws Exception {
        Path tool = Path.of("../infra/scripts/Test-SentinelTopology.py").toAbsolutePath().normalize();
        var process = new ProcessBuilder(System.getenv().getOrDefault("ENJOY_PYTHON", "python"),
                tool.toString(),action,"--state",state.toString())
                .redirectErrorStream(true).start();
        assertThat(process.waitFor(60,TimeUnit.SECONDS)).as("local ensemble action %s",action).isTrue();
        String result = new String(process.getInputStream().readAllBytes()).strip();
        assertThat(process.exitValue()).as(result).isZero();
        return result;
    }

    /** 轮询主节点状态和双客户端连通性，超时时保留最后一次连接异常以便定位故障。 */
    private static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        RuntimeException last = null;
        do {
            try { if (condition.getAsBoolean()) return; }
            catch (RuntimeException failure) { last = failure; }
            Thread.sleep(100);
        } while (System.nanoTime() < end);
        throw new AssertionError("Redis topology did not converge", last);
    }
}
