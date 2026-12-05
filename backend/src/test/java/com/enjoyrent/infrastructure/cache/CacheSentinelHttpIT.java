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

/** Requires a disposable ensemble created by Test-SentinelTopology.py; exits its current master. */
@EnabledIfSystemProperty(named="test.sentinel.state", matches=".+")
class CacheSentinelHttpIT {
    @TempDir Path work;
    static Path state, manifest;
    static String endpoints, host;

    @TestPropertySource(properties={"phase1.group=crash", "spring.data.redis.sentinel.master=enjoy-cache",
            "app.business-cache.mode=TWO_LEVEL", "app.cache.property-bloom.mode=ENFORCE", "app.cache.property-events.enabled=false",
            "app.business-cache.max-fallback-loads=2"})
    abstract static class Config extends NodeConfig {
        @DynamicPropertySource static void sentinel(DynamicPropertyRegistry r) {
            r.add("spring.data.redis.sentinel.nodes", () -> endpoints);
            r.add("app.cache.topology.manifest", () -> manifest.toString());
            if ("192.168.100.90".equals(host)) {
                r.add("spring.data.redis.password", () -> Objects.requireNonNull(System.getenv("REDIS_SIM_PASSWORD")));
                r.add("spring.data.redis.sentinel.password", () -> Objects.requireNonNull(System.getenv("REDIS_SIM_PASSWORD")));
            }
        }
    }
    @TestPropertySource(properties="phase1.node=one") static class One extends Config {}
    @TestPropertySource(properties="phase1.node=two") static class Two extends Config {}

    @Test void crashReconnectBeforeGrantAndRebuild() throws Exception {
        state = Path.of(System.getProperty("test.sentinel.state")).toAbsolutePath().normalize();
        var topology = JsonMapper.builder().build().readTree(state.toFile());
        Path ensemble = Path.of(topology.path("root").asText()).toRealPath();
        assertThat(ensemble.getParent()).isEqualTo(Path.of(System.getProperty("java.io.tmpdir")).toRealPath());
        assertThat(ensemble.getFileName().toString()).startsWith("enjoy-sentinel-");
        host = topology.path("host").asText("127.0.0.1");
        assertThat(host).isIn("127.0.0.1","192.168.100.90");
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

    private void checkFailover(Node a, Node b) throws Exception {
        var fenceA = a.context.getApplicationContext().getBean(CacheMasterFence.class);
        var fenceB = b.context.getApplicationContext().getBean(CacheMasterFence.class);
        var redA = a.context.getApplicationContext().getBean(RedissonClient.class);
        var redB = b.context.getApplicationContext().getBean(RedissonClient.class);
        await(() -> fenceA.current().isPresent() && fenceB.current().isPresent());
        var old = fenceA.current().orElseThrow();
        assertThat(fenceB.current()).contains(old);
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
        runEnsemble("authorize");
        await(() -> fenceA.current().isPresent() && fenceB.current().isPresent());
        System.out.printf("SENTINEL_HTTP nodes=2 failover=%s old_epoch=%d new_epoch=%d hidden=404 new_id=%d new_http=200 old_login_untrusted=503 old_login_after=401 new_login=200 stale_copy_present=true same_grant_latched=true%n",
                failover,old.configEpoch(),fresh.configEpoch(),newId);
    }

    private static String runEnsemble(String action) throws Exception {
        Path tool = Path.of("../infra/scripts/Test-SentinelTopology.py").toAbsolutePath().normalize();
        var process = new ProcessBuilder("python",tool.toString(),action,"--state",state.toString())
                .redirectErrorStream(true).start();
        assertThat(process.waitFor(60,TimeUnit.SECONDS)).as("local ensemble action %s",action).isTrue();
        String result = new String(process.getInputStream().readAllBytes()).strip();
        assertThat(process.exitValue()).as(result).isZero();
        return result;
    }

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
