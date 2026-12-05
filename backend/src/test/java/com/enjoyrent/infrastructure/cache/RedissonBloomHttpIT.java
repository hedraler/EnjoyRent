package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.LongCodec;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.test.context.*;

import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.util.*;

import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP, MySQL statement counts, quorum and production client configuration; a small layout yields genuine collisions. */
class RedissonBloomHttpIT {
    @TempDir Path work;
    @TestPropertySource(properties = {"phase1.group=bloom-http-v2", "app.cache.property-bloom.mode=ENFORCE", "app.business-cache.mode=TWO_LEVEL",
            "spring.data.redis.sentinel.master=enjoy-cache", "spring.jmx.enabled=true",
            "app.cache.property-bloom.expected-insertions=10", "app.cache.property-bloom.probability=0.5",
            "app.cache.property-bloom.retire-grace=250ms"})
    static class Config extends NodeConfig {
        @DynamicPropertySource static void endpoints(DynamicPropertyRegistry r) {
            r.add("spring.data.redis.sentinel.nodes", () -> Objects.requireNonNull(System.getProperty("property.it.sentinels")));
            r.add("app.cache.topology.manifest", () -> files.resolve("permit.properties").toString());
            String password = System.getenv("REDIS_SIM_PASSWORD");
            if (password != null && !password.isBlank()) {
                r.add("spring.data.redis.password", () -> password);
                r.add("spring.data.redis.sentinel.password", () -> password);
            }
        }
    }

    @Test void realCollisionsAndDamagedGenerationsReadMysqlAndStayRecoverableThroughManagementOperations() throws Exception {
        files = work;
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        pem("private", pair.getPrivate().getEncoded());
        pem("public", pair.getPublic().getEncoded());
        Files.write(files.resolve("owner.key"), new byte[32]);
        var grant = files.resolve("permit.properties");
        Files.copy(Path.of(System.getProperty("property.it.permit")), grant);
        try (var db = new WalletTestDatabase("enjoy_rent_schema.sql", "migrate_property_id_gate.sql")) {
            database = db;
            try (var n = new Node(Config.class)) {
                try {
                    fixture(n);
                    var mbeans = ManagementFactory.getPlatformMBeanServer();
                    var name = new ObjectName("com.enjoyrent.cache:type=PropertyIdBloom");
                    assertThat(mbeans.getAttribute(name, "Mode")).isEqualTo("ENFORCE");
                    assertThat(mbeans.invoke(name, "rebuild", null, null)).isEqualTo(true);
                    String base = ROOT + "bloom-http-v2:{bf:property:v2}";
                    String live = active(n, base);
                    var redisson = n.context.getApplicationContext().getBean(RedissonClient.class);
                    var filter = redisson.<Long>getBloomFilter(live, LongCodec.INSTANCE);
                    var actual = Set.of(10L, 20L, 30L, 42L);
                    long collision = 0, absent = 0;
                    for (long i = 1; i <= 42; i++) if (!actual.contains(i)) {
                        if (filter.contains(i)) collision = i;
                        else absent = i;
                    }
                    assertThat(absent).isPositive();
                    assertThat(collision).isPositive();
                    assertThat(n.bloom.definitelyAbsent(absent)).as("Redisson and guarded script agree for %s", absent).isTrue();
                    assertThat(read(n, absent, 404)).as("covered id=%s %s %s", absent, n.bloom.metrics(), n.cache.metrics()).isZero();
                    long collisionSql = read(n, collision, 404);
                    assertThat(collisionSql).isOne();
                    assertThat(n.redis.delete(live)).isTrue();
                    filter.add(10L);
                    long bitsSql = read(n, 20L, 200);
                    assertThat(bitsSql).isPositive();
                    assertThat(n.bloom.confirmCreated(10)).isFalse();
                    assertThat(mbeans.invoke(name, "reconcile", null, null)).isEqualTo(true);
                    assertThat(n.redis.delete(active(n, base) + ":config")).isTrue();
                    long configSql = read(n, 30L, 200);
                    assertThat(configSql).isPositive();
                    assertThat(mbeans.invoke(name, "reconcile", null, null)).isEqualTo(true);
                    var pause = mbeans.invoke(name, "pauseForImport", null, null);
                    assertThat(n.bloom.definitelyAbsent(absent)).isFalse();
                    assertThat(mbeans.invoke(name, "resumeAfterImport", new Object[]{pause}, new String[]{"java.lang.String"})).isEqualTo(true);
                    assertThat(mbeans.invoke(name, "rebuild", null, null)).isEqualTo(true);
                    String preRecovery = active(n, base);
                    var properties = new Properties();
                    try (var in = Files.newInputStream(grant)) { properties.load(in); }
                    properties.setProperty("recoveryId", "test-" + UUID.randomUUID());
                    var updated = files.resolve("new-grant");
                    try (var out = Files.newOutputStream(updated)) { properties.store(out, null); }
                    Files.move(updated, grant, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    assertThat(read(n, absent, 404)).isOne();
                    assertThat(mbeans.invoke(name, "reconcile", null, null)).isEqualTo(true);
                    assertThat(active(n, base)).isNotEqualTo(preRecovery);
                    until(() -> {
                        n.bloom.reconcile();
                        return !n.redis.hasKey(preRecovery) && !n.redis.hasKey(preRecovery + ":config");
                    });
                    assertThat(read(n, absent, 404)).isZero();
                    System.out.printf("RBF_HTTP covered=%d status=404 sql=0 collision=%d status=404 sql=%d damagedBits=200 sql=%d missingConfig=200 sql=%d rotatedBeforeRebuild=404 sql=1 retiredPairRemoved=true%n",
                            absent, collision, collisionSql, bitsSql, configSql);
                } finally {
                    try (var keysToRemove = n.redis.scan(ScanOptions.scanOptions().match(ROOT + "*").count(128).build())) {
                        while (keysToRemove.hasNext()) n.redis.delete(keysToRemove.next());
                    }
                }
            }
        } finally { database = null; }
    }

    private static String active(Node n, String base) {
        return base + ":gen:" + Objects.requireNonNull(n.redis.opsForHash().get(base + ":meta", "active"));
    }
    private static long read(Node n, long id, int expected) throws Exception {
        long start = n.sql.propertySelects.sum();
        var response = n.data(n.send("/api/properties/" + id, "GET", null, null), expected);
        if (expected == 200) assertThat(response.path("id").asLong()).isEqualTo(id);
        return n.sql.propertySelects.sum() - start;
    }
}
