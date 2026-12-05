package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.catalog.cache.PropertyPublicLoader;
import com.enjoyrent.catalog.cache.PublicPropertyContent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import tools.jackson.databind.JsonNode;

import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

final class Phase3UnpublishJourney {
    private Phase3UnpublishJourney() {}

    static void verify(Node a, Node b, JdbcTemplate db, long property, long unit, long version,
                       String owner, long coop, long post, long booking) throws Exception {
        String prefix = ROOT + "journey:";
        String detail = "/api/properties/" + property;
        String valueKey = prefix + "property.public:" + property;
        String rankRoot = prefix + "{rec:home}:";
        String bookingPath = "/api/bookings/" + booking;
        var paid = b.data(b.send(bookingPath,"GET",null,owner),200);
        assertThat(paid.path("status").asText()).isEqualTo("PAID");
        assertThat(paid.path("source").path("postId").asLong()).isEqualTo(post);
        assertThat(paid.path("source").path("cooperationId").asLong()).isEqualTo(coop);
        long touch = paid.path("source").path("touchId").asLong();
        assertThat(touch).isPositive();
        String member = Long.toString(post);
        String active = a.redis.opsForValue().get(rankRoot+"current");
        assertThat(active).isNotBlank();
        assertThat(a.redis.opsForZSet().score(rankRoot+active+":scores",member)).isNotNull();

        until(() -> a.cache.subscriptionReady() && b.cache.subscriptionReady());
        // Let B's earlier detail expire. A should still have an observable old value at write time.
        until(() -> b.cache.localVersion("property.public",property) < 0);
        assertThat(a.data(a.send(detail,"GET",null,null),200).path("version").asLong()).isEqualTo(version);
        assertThat(a.cache.localVersion("property.public",property)).isEqualTo(version);
        a.redis.delete(valueKey);
        assertThat(a.redis.opsForValue().get(valueKey+":version")).isEqualTo(Long.toString(version));
        assertThat(contains(home(b),post)).isTrue();
        var captured = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        PropertyPublicLoader loader = AopTestUtils.getUltimateTargetObject(
                b.context.getApplicationContext().getBean("property.public"));
        // encode runs after the source SELECT has committed and before the conditional Redis fill.
        doAnswer(call -> {
            VersionedCacheLoader.Snapshot<PublicPropertyContent> old = call.getArgument(0);
            if (old.value() != null && old.value().id() == property && old.version() == version) pause(captured,resume);
            return call.callRealMethod();
        }).when(loader).encode(any());
        long next = version + 1;
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var slow = worker.submit(() -> b.send(detail,"GET",null,null));
            try {
                assertThat(captured.await(6,TimeUnit.SECONDS)).as("B captured old public content").isTrue();
                a.data(a.send("/api/owner/properties/"+property+"/publication","PUT",
                        Map.of("version",version,"published",false),owner),200);
                until(() -> a.cache.localVersion("property.public",property) == next
                         && b.cache.localVersion("property.public",property) == next);
            } finally { resume.countDown(); }
            b.data(slow.get(10,TimeUnit.SECONDS),404);
        }
        assertThat(contains(home(b),post)).as("cached homepage candidates must pass live eligibility").isFalse();
        for (Node node : List.of(a,b)) {
            long localHits = node.cache.metrics().get("l1Hits");
            node.data(node.send(detail,"GET",null,null),404);
            assertThat(node.cache.metrics().get("l1Hits")).isEqualTo(localHits);
        }
        assertThat(a.redis.opsForValue().get(valueKey)).isNull();
        assertThat(a.redis.opsForValue().get(valueKey+":version")).isEqualTo(Long.toString(next));
        long rankVersion = db.queryForObject("SELECT rank_version FROM community_post WHERE id=?",Long.class,post);
        until(() -> {
            String live = a.redis.opsForValue().get(rankRoot+"current");
            return live != null && a.redis.opsForZSet().score(rankRoot+live+":scores",member) == null
                    && Long.toString(rankVersion).equals(a.redis.opsForHash().get(rankRoot+live+":versions",member));
        });
        var after = b.data(b.send(bookingPath,"GET",null,owner),200);
        assertThat(after.path("status").asText()).isEqualTo("PAID");
        assertThat(after.path("unitId").asLong()).isEqualTo(unit);
        assertThat(after.path("propertyId").asLong()).isEqualTo(property);
        assertThat(after.path("source")).isEqualTo(paid.path("source"));
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM booking b
                JOIN promotion_touch t ON t.id=JSON_EXTRACT(b.source_json,'$.touchId')
                  AND t.post_id=JSON_EXTRACT(b.source_json,'$.postId')
                  AND t.cooperation_id=JSON_EXTRACT(b.source_json,'$.cooperationId')
                  AND t.unit_id=b.unit_id AND t.tenant_user_id=b.tenant_user_id
                JOIN booking_payment p ON p.booking_id=b.id
                WHERE b.id=? AND b.property_id=? AND b.unit_id=? AND b.status='PAID'
                  AND t.id=? AND t.post_id=? AND t.cooperation_id=? AND p.amount_fen=5000 AND p.status='PAID'
                """,Long.class,booking,property,unit,touch,post,coop)).isOne();
        System.out.printf("PHASE3_UNPUBLISH property=%d unit=%d post=%d cooperation=%d touch=%d booking=%d "
                +"staleRead=404 freshA=404 freshB=404 redisValueAbsent=true version=%d homeRemoved=true rankTombstone=%d bookingPaidFen=5000 sourceRetained=true%n",
                property,unit,post,coop,touch,booking,next,rankVersion);
    }

    private static JsonNode home(Node node) throws Exception {
        return node.data(node.send("/api/posts?page=1&size=10","GET",null,null),200).path("items");
    }
    private static boolean contains(JsonNode items,long post) {
        for (var item : items) if (item.path("id").asLong() == post) return true;
        return false;
    }
}
