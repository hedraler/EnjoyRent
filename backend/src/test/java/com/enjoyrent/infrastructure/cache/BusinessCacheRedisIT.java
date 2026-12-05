package com.enjoyrent.infrastructure.cache;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.enjoyrent.infrastructure.cache.TestCacheRegions.*;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** 在真实 Redis 上核对序列化、Hash 回填、TTL 以及冷本机缓存读取共享数据的行为。 */
class BusinessCacheRedisIT {
    @Test
    void storesRegionFormatsWithExpiryAndRestoresTypedObjectsInAFreshContext() {
        var factory = new LettuceConnectionFactory(System.getProperty("test.redis.host", "127.0.0.1"),
                Integer.getInteger("test.redis.port", 16379));
        factory.afterPropertiesSet();
        var redis = new StringRedisTemplate(factory);
        String namespace = "enjoy-rent:test:business-cache:" + UUID.randomUUID();
        String publicKey = namespace + ":" + PUBLIC_KEY;
        String statsKey = namespace + ":" + STATS_KEY;
        var content = new PublicPropertyContent("房源第七版");
        var stats = new PropertyStats(12, 3, 5);

        try {
            Source source = mock();
            when(source.content("42:7")).thenReturn(content);
            when(source.stats("42")).thenReturn(stats);
            // 缺少两个字段的旧 Hash 应重建全部计数。
            redis.opsForHash().put(statsKey, "likes", "999");
            redis.expire(statsKey, Duration.ofMinutes(5));
            try (var first = TestCacheRegions.open(redis, source, namespace)) {
                var cache = first.getBean(BusinessCache.class);
                assertThat(cache.get(PUBLIC_KEY)).isSameAs(content);
                assertThat(cache.get(STATS_KEY)).isSameAs(stats);
                assertThat(cache.get(STATS_KEY)).isSameAs(stats);
            }
            verify(source).content("42:7");
            verify(source).stats("42");
            assertThat(redis.type(publicKey)).isEqualTo(DataType.STRING);
            assertThat(redis.opsForValue().get(publicKey)).isEqualTo(JSON.writeValueAsString(content));
            assertThat(redis.type(statsKey)).isEqualTo(DataType.HASH);
            assertThat(redis.<String, String>opsForHash().entries(statsKey))
                    .isEqualTo(Map.of("likes", "12", "favorites", "3", "comments", "5"));
            assertThat(redis.getExpire(publicKey, MILLISECONDS)).isBetween(1L, PUBLIC_TTL.toMillis());
            assertThat(redis.getExpire(statsKey, MILLISECONDS)).isBetween(1L, STATS_TTL.toMillis());

            Source coldSource = mock();
            try (var second = TestCacheRegions.open(redis, coldSource, namespace)) {
                var cache = second.getBean(BusinessCache.class);
                Object fromJson = cache.get(PUBLIC_KEY);
                Object fromHash = cache.get(STATS_KEY);
                assertThat(fromJson).isExactlyInstanceOf(PublicPropertyContent.class).isEqualTo(content);
                assertThat(fromHash).isExactlyInstanceOf(PropertyStats.class).isEqualTo(stats);
                assertThat(cache.get(PUBLIC_KEY)).isSameAs(fromJson);
                assertThat(cache.get(STATS_KEY)).isSameAs(fromHash);
            }
            verifyNoInteractions(coldSource);
        } finally {
            try {
                redis.delete(List.of(publicKey, statsKey));
            } finally {
                factory.destroy();
            }
        }
    }
}
