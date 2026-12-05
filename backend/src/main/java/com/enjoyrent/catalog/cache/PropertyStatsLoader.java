package com.enjoyrent.catalog.cache;

import com.enjoyrent.infrastructure.cache.VersionedCacheLoader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** 统计版本和三项公共总数以单个 Redis Hash 分享，个人资料及关系独立查询。 */
@Component(PropertyCacheKeys.STATS)
@RequiredArgsConstructor
public class PropertyStatsLoader implements VersionedCacheLoader<PropertyStats> {
    private static final List<String> FIELDS = List.of("likes", "favorites", "comments", "version");
    private final PropertyStatsStore store;

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Long currentVersion(long id) {
        return store.version(id);
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Snapshot<PropertyStats> load(long id) {
        return store.counts(id);
    }

    @Override public Duration localTtl() { return Duration.ofSeconds(2); }
    @Override public long maximumWeight() { return 20_000; }
    @Override public Duration redisTtl() {
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(20_000, 30_001));
    }
    @Override public List<String> hashFields() { return FIELDS; }

    @Override
    public List<String> encode(Snapshot<PropertyStats> entry) {
        var value = entry.value();
        return List.of(Long.toString(value.likes()), Long.toString(value.favorites()),
                Long.toString(value.comments()), Long.toString(entry.version()));
    }

    @Override
    public Snapshot<PropertyStats> decode(long id, List<String> fields) {
        if (fields.size() != FIELDS.size()) return null;
        try {
            long likes = Long.parseLong(fields.get(0)), favorites = Long.parseLong(fields.get(1));
            long comments = Long.parseLong(fields.get(2)), version = Long.parseLong(fields.get(3));
            if (likes < 0 || favorites < 0 || comments < 0 || version < 0) return null;
            return new Snapshot<>(version, new PropertyStats(likes, favorites, comments));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
