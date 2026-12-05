package com.enjoyrent.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.context.support.TestPropertySourceUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

@TestConfiguration(proxyBeanMethods = false)
class TestCacheRegions {
    static final String PUBLIC_KEY = "property.public:42:7";
    static final String STATS_KEY = "property.stats:42";
    static final Duration PUBLIC_TTL = Duration.ofHours(6);
    static final Duration STATS_TTL = Duration.ofSeconds(25);
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final List<String> STAT_FIELDS = List.of("likes", "favorites", "comments");

    record PublicPropertyContent(String title) {}
    record PropertyStats(long likes, long favorites, long comments) {}

    interface Source {
        PublicPropertyContent content(String entryKey);
        PropertyStats stats(String entryKey);
    }

    static AnnotationConfigApplicationContext open(StringRedisTemplate redis, Source source, String prefix) {
        var context = new AnnotationConfigApplicationContext();
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                "app.business-cache.redis-prefix=" + prefix, "app.business-cache.max-fallback-loads=1");
        context.getBeanFactory().registerSingleton("redis", redis);
        context.getBeanFactory().registerSingleton("source", source);
        context.register(BusinessCache.class, TestCacheRegions.class);
        context.refresh();
        return context;
    }

    @Bean("property.public")
    BusinessCacheLoader<PublicPropertyContent> publicRegion(Source source) {
        return new BusinessCacheLoader<>() {
            public Caffeine<Object, Object> localPolicy() {
                return Caffeine.newBuilder().maximumSize(32).expireAfterWrite(Duration.ofMinutes(5));
            }

            public void validateEntryKey(String key) {
                int separator = key.indexOf(':');
                if (separator <= 0) throw new IllegalArgumentException("需要房源 ID 和版本");
                positiveId(key.substring(0, separator));
                positiveId(key.substring(separator + 1));
            }

            public PublicPropertyContent readRedis(StringRedisTemplate redis, String key) {
                String json = redis.opsForValue().get(key);
                return json == null ? null : JSON.readValue(json, PublicPropertyContent.class);
            }

            public PublicPropertyContent loadSource(String key) {
                return source.content(key);
            }

            public void writeRedis(StringRedisTemplate redis, String key, PublicPropertyContent value) {
                redis.opsForValue().set(key, JSON.writeValueAsString(value), PUBLIC_TTL);
            }
        };
    }

    private static final DefaultRedisScript<Long> STORE_STATS = new DefaultRedisScript<>("""
            redis.call('HSET', KEYS[1], 'likes', ARGV[1], 'favorites', ARGV[2], 'comments', ARGV[3])
            return redis.call('PEXPIRE', KEYS[1], ARGV[4])
            """, Long.class);

    @Bean("property.stats")
    BusinessCacheLoader<PropertyStats> statsRegion(Source source) {
        return new BusinessCacheLoader<>() {
            public Caffeine<Object, Object> localPolicy() {
                return Caffeine.newBuilder().maximumSize(64).expireAfterWrite(Duration.ofSeconds(2));
            }

            public void validateEntryKey(String key) {
                positiveId(key);
            }

            public PropertyStats readRedis(StringRedisTemplate redis, String key) {
                List<String> fields = redis.<String, String>opsForHash().multiGet(key, STAT_FIELDS);
                if (fields.size() != STAT_FIELDS.size() || fields.stream().anyMatch(Objects::isNull)) return null;
                return new PropertyStats(Long.parseLong(fields.get(0)), Long.parseLong(fields.get(1)),
                        Long.parseLong(fields.get(2)));
            }

            public PropertyStats loadSource(String key) {
                return source.stats(key);
            }

            public void writeRedis(StringRedisTemplate redis, String key, PropertyStats value) {
                redis.execute(STORE_STATS, List.of(key), Long.toString(value.likes()), Long.toString(value.favorites()),
                        Long.toString(value.comments()), Long.toString(STATS_TTL.toMillis()));
            }
        };
    }

    private static void positiveId(String text) {
        long id = Long.parseLong(text);
        if (id <= 0 || !Long.toString(id).equals(text)) throw new IllegalArgumentException("需要正整数标识");
    }
}
