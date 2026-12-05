package com.enjoyrent.infrastructure.cache;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;

/** 冷 HTTP 请求按 ID 类别分开计量。影子比对只读主键和位图，不预热详情缓存。 */
final class PropertyBloomHttpComparison {
    @TestPropertySource(properties = {"phase1.group=coverage-on", "app.business-cache.mode=TWO_LEVEL", "app.cache.property-bloom.mode=LEGACY"})
    static class On extends NodeConfig {}
    @TestPropertySource(properties = {"phase1.group=coverage-off", "app.business-cache.mode=TWO_LEVEL", "app.cache.property-bloom.enabled=false"})
    static class Off extends NodeConfig {}

    private record Group(String name, List<Long> ids, int status) {}
    private record Shadow(List<Long> gaps, int falsePositives) {}

    static void run(Node writer, String ownerToken) throws Exception {
        List<Group> groups;
        Shadow shadow;
        try (var on = new Node(On.class)) {
            until(on.cache::subscriptionReady);
            assertThat(on.bloom.reconcile()).isTrue();
            assertThat(on.redis.opsForHash().get(ROOT + "coverage-on:{bf:property}:meta", "high")).isEqualTo("42");
            shadow = shadow(on);
            writer.data(writer.send("/api/owner/properties/30/publication", "PUT",
                    java.util.Map.of("version", 17, "published", false), ownerToken), 200);
            long newId = importAfterScan(writer);
            assertThat(newId).isGreaterThan(42L);
            groups = List.of(new Group("published", List.of(10L, 20L, 42L), 200),
                    new Group("covered_gap", shadow.gaps(), 404),
                    new Group("new_commit", List.of(newId), 200),
                    new Group("outside_gap", List.of(newId + 1_000_000, newId + 2_000_000), 404),
                    new Group("hidden", List.of(30L), 404));
            for (Group group : groups) measure(on, true, group, shadow.falsePositives());
        }
        try (var off = new Node(Off.class)) {
            until(off.cache::subscriptionReady);
            for (Group group : groups) measure(off, false, group, shadow.falsePositives());
        }
    }

    private static Shadow shadow(Node on) {
        var primary = new JdbcTemplate(database.source()).queryForList("SELECT id FROM rental_property ORDER BY id", Long.class);
        assertThat(primary).containsExactly(10L, 20L, 30L, 42L);
        var gaps = new ArrayList<Long>();
        int collisions = 0;
        var before = on.bloom.metrics();
        for (long id = 1; id <= 42; id++) {
            boolean excluded = on.bloom.definitelyAbsent(id);
            if (primary.contains(id)) assertThat(excluded).as("existing id=%s", id).isFalse();
            else {
                gaps.add(id);
                if (!excluded) collisions++;
            }
        }
        assertThat(on.bloom.metrics().bypassed()).isEqualTo(before.bypassed());
        System.out.printf(Locale.ROOT, "PHASE1_BLOOM_SHADOW high=42 present=%d gaps=%d falseNegative=0 falsePositive=%d falsePositivePct=%.3f%n",
                primary.size(), gaps.size(), collisions, 100d * collisions / gaps.size());
        return new Shadow(List.copyOf(gaps), collisions);
    }

    /** 同一事务持共享锁、自增分配、写入实际单元和快照。模拟已提交但未及时补位的批量导入。 */
    static long importAfterScan(Node writer) {
        var context = writer.context.getApplicationContext();
        var db = context.getBean(JdbcTemplate.class);
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        return tx.execute(status -> {
            assertThat(db.queryForObject("SELECT resource_name FROM maintenance_gate WHERE resource_name='rental_property' FOR SHARE",
                    String.class)).isEqualTo("rental_property");
            assertThat(db.update("""
                    INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published)
                    SELECT owner_user_id,verified_owner_id,rental_mode,SHA2(UUID(),256),'APPROVED',TRUE
                    FROM rental_property WHERE id=42
                    """)).isOne();
            long id = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            db.update("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'WHOLE')", id);
            long unitId = db.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            assertThat(db.update("""
                    INSERT INTO property_revision(property_id,revision_number,snapshot_json)
                    SELECT ?,1,JSON_SET(snapshot_json,'$.units[0].id',CAST(? AS UNSIGNED),'$.input.title','核对上界后的新房源')
                    FROM property_revision WHERE property_id=42 AND revision_number=1
                    """, id, unitId)).isOne();
            return id;
        });
    }

    private static void measure(Node n, boolean enabled, Group group, int falsePositives) throws Exception {
        long baselineSql = n.sql.statements.sum();
        var start = n.bloom.metrics();
        var cache = n.cache.metrics();
        for (long id : group.ids()) {
            var body = n.data(n.send("/api/properties/" + id, "GET", null, null), group.status());
            if (group.status() == 200) assertThat(body.path("id").asLong()).isEqualTo(id);
        }
        long sql = n.sql.statements.sum() - baselineSql;
        var end = n.bloom.metrics();
        long reads = end.redisReads() - start.redisReads();
        long excluded = end.excluded() - start.excluded();
        long outside = end.outside() - start.outside();
        long redis = n.cache.metrics().get("redisCommands") - cache.get("redisCommands") + reads;
        System.out.printf(Locale.ROOT, "PHASE1_BLOOM_HTTP enabled=%s category=%s n=%d status=%d sql=%d redis=%d bloomReads=%d excluded=%d outside=%d%n",
                enabled, group.name(), group.ids().size(), group.status(), sql, redis, reads, excluded, outside);
        if (!enabled) assertThat(reads).isZero();
        if (group.name().equals("covered_gap")) {
            assertThat(sql).isEqualTo(enabled ? falsePositives : group.ids().size());
            assertThat(excluded).isEqualTo(enabled ? group.ids().size() - falsePositives : 0);
        } else {
            assertThat(excluded).isZero();
            assertThat(sql).isPositive();
        }
        if (group.name().equals("outside_gap") || group.name().equals("new_commit")) {
            if (enabled) assertThat(outside).isGreaterThanOrEqualTo((long) group.ids().size());
            else assertThat(outside).isZero();
        }
    }
}
