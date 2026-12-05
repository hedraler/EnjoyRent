package com.enjoyrent.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.enjoyrent.infrastructure.cache.VersionedCacheLoader.Snapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Reads coalesce on the observed local entry. An invalidation creates a new identity and a new flight. */
final class VersionedRegion<T> {
    private static final Logger log = LoggerFactory.getLogger(VersionedRegion.class);
    private static final int READ_ATTEMPTS = 6;

    /** Deliberately retain identity equality: an evicted and recreated entry is distinct even at the same version. */
    private static final class Slot<T> {
        final long version;
        final T value;
        Slot(long version, T value) { this.version = version; this.value = value; }
    }

    private record Outcome<T>(boolean retry, T value) {
        static <T> Outcome<T> restart() { return new Outcome<>(true, null); }
        static <T> Outcome<T> done(T value) { return new Outcome<>(false, value); }
    }

    private final VersionedCacheLoader<T> loader;
    private final Cache<Long, Slot<T>> local;
    private final ConcurrentHashMap<Slot<T>, CompletableFuture<Outcome<T>>> flights = new ConcurrentHashMap<>();
    private final VersionedRedisStore store;
    private final List<String> fields;
    private final String keyPrefix;
    private final BusinessCache.Mode mode;
    private final Semaphore permits;
    private final Consumer<String> count;
    private final PublicCacheGuards guards;
    private final String lockPrefix;

    VersionedRegion(VersionedCacheLoader<T> loader, VersionedRedisStore store, String keyPrefix,
                    BusinessCache.Mode mode, Semaphore permits, Consumer<String> count) {
        this(loader, store, keyPrefix, mode, permits, count, null, "");
    }

    VersionedRegion(VersionedCacheLoader<T> loader, VersionedRedisStore store, String keyPrefix,
                    BusinessCache.Mode mode, Semaphore permits, Consumer<String> count, PublicCacheGuards guards,
                    String lockPrefix) {
        this.loader = loader;
        this.store = store;
        this.keyPrefix = keyPrefix;
        this.mode = mode;
        this.permits = permits;
        this.count = count;
        this.guards = guards;
        this.lockPrefix = lockPrefix;
        fields = List.copyOf(loader.hashFields());
        if (fields.stream().distinct().count() != fields.size()) throw new IllegalArgumentException("Hash 字段名重复");
        local = Caffeine.newBuilder().maximumWeight(loader.maximumWeight()).expireAfterWrite(loader.localTtl())
                .<Long, Slot<T>>weigher((id, slot) -> slot.value == null ? 1 : Math.max(1, loader.weight(slot.value)))
                .build();
    }

    static long parseId(String text) {
        long id = Long.parseLong(text);
        if (id <= 0 || !Long.toString(id).equals(text)) throw new IllegalArgumentException("房源标识必须为正整数");
        return id;
    }

    T get(long id) {
        count.accept("requests");
        if (mode == BusinessCache.Mode.DIRECT) return direct(id);
        for (int attempt = 0; attempt < READ_ATTEMPTS; attempt++) {
            if (mode == BusinessCache.Mode.TWO_LEVEL) count.accept("l1Reads");
            var expected = currentSlot(id);
            if (expected.value != null) {
                count.accept("l1Hits");
                return expected.value;
            }
            var result = coalescedRead(id, expected);
            if (!result.retry()) return result.value();
        }
        var last = boundedFallback(id, currentSlot(id));
        if (last.retry()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "房源正在更新，请重试");
        return last.value();
    }

    private Slot<T> currentSlot(long id) {
        return local.asMap().computeIfAbsent(id, key -> new Slot<>(-1, null));
    }

    private Outcome<T> coalescedRead(long id, Slot<T> expected) {
        var future = new CompletableFuture<Outcome<T>>();
        var prior = flights.putIfAbsent(expected, future);
        if (prior != null) {
            try { return prior.join(); }
            catch (CompletionException e) {
                if (e.getCause() instanceof RuntimeException cause) throw cause;
                if (e.getCause() instanceof Error cause) throw cause;
                throw e;
            }
        }
        try {
            Outcome<T> result;
            try { result = read(id, expected); }
            catch (VersionedRedisStore.Unavailable unavailable) {
                result = boundedFallback(id, expected);
            }
            future.complete(result);
            return result;
        } catch (RuntimeException | Error failure) {
            future.completeExceptionally(failure);
            throw failure;
        } finally {
            flights.remove(expected, future);
        }
    }

    private Outcome<T> read(long id, Slot<T> expected) {
        String key = keyPrefix + id;
        var shared = probe(key);
        var hit = cached(id, expected, shared);
        if (hit != null) return hit;
        if (loader.definitelyAbsent(id)) return missing(id, expected);
        if (guards != null && guards.hot(id)) {
            return guards.rebuild(lockPrefix + id, () -> probe(key), entry -> cached(id, expected, entry),
                    () -> {
                        var checked = probe(key);
                        var cached = cached(id, expected, checked);
                        return cached != null ? cached : withPermit(() -> rebuild(id, key, expected, checked));
                    }, count);
        }
        return withPermit(() -> rebuild(id, key, expected, shared));
    }

    private VersionedRedisStore.Entry probe(String key) {
        count.accept("l2Reads");
        return store.read(key, fields);
    }

    private Outcome<T> cached(long id, Slot<T> expected, VersionedRedisStore.Entry shared) {
        if (shared.marker() >= expected.version && !shared.fields().isEmpty()) {
            var candidate = loader.decode(id, shared.fields());
            if (candidate != null && candidate.value() != null && candidate.version() == shared.marker()) {
                count.accept("l2Hits");
                return install(id, expected, candidate);
            }
        }
        return null;
    }

    private Outcome<T> rebuild(long id, String key, Slot<T> expected, VersionedRedisStore.Entry shared) {
        if (shared.marker() < 0) {
            if (store.initializeMissing(key, () -> readVersion(id))) return missing(id, expected);
            shared = probe(key);
            var hit = cached(id, expected, shared);
            if (hit != null) return hit;
            if (shared.marker() < 0) return Outcome.restart();
        }
        var candidate = load(id);
        if (candidate == null) return missing(id, expected);
        if (candidate.version() < expected.version) return conflict();
        Long conflictFloor = store.fill(key, shared.marker(), candidate, loader, fields);
        if (conflictFloor != null) {
            if (conflictFloor >= 0) advance(id, conflictFloor);
            return conflict();
        }
        return install(id, expected, candidate);
    }

    private Snapshot<T> load(long id) {
        count.accept("sourceReads");
        return loader.load(id);
    }

    private Long readVersion(long id) {
        count.accept("versionReads");
        return loader.currentVersion(id);
    }

    private static <T> T value(Snapshot<T> entry) { return entry == null ? null : entry.value(); }

    private Outcome<T> boundedFallback(long id, Slot<T> expected) {
        count.accept("fallbacks");
        return withPermit(() -> {
            var snapshot = load(id);
            // Validate against the same slot captured before this primary read, without installing its value.
            if (snapshot != null && snapshot.version() < expected.version) return conflict();
            if (local.getIfPresent(id) != expected) return conflict();
            return Outcome.done(value(snapshot));
        });
    }

    T direct(long id) { return withPermit(() -> value(load(id))); }

    private <R> R withPermit(Supplier<R> work) {
        if (guards != null) guards.checkRate();
        if (!permits.tryAcquire()) {
            count.accept("capacityRejects");
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "缓存回源繁忙，请重试");
        }
        try { return work.get(); }
        finally { permits.release(); }
    }

    private Outcome<T> install(long id, Slot<T> expected, Snapshot<T> candidate) {
        var next = new Slot<>(candidate.version(), mode == BusinessCache.Mode.TWO_LEVEL ? candidate.value() : null);
        return local.asMap().replace(id, expected, next) ? Outcome.done(candidate.value()) : conflict();
    }

    private Outcome<T> missing(long id, Slot<T> expected) {
        // Do not create a negative data cache or remove a concurrently installed higher floor.
        boolean unchanged = expected.version < 0
                ? local.asMap().remove(id, expected)
                : local.asMap().replace(id, expected, new Slot<>(expected.version, null));
        return unchanged ? Outcome.done(null) : conflict();
    }

    private Outcome<T> conflict() {
        count.accept("conflicts");
        return Outcome.restart();
    }

    /** Advance only on a strictly newer version. A duplicate event must not evict a valid same-version fill. */
    void advance(long id, long version) {
        if (mode == BusinessCache.Mode.DIRECT) return;
        var slots = local.asMap();
        for (;;) {
            var current = slots.get(id);
            if (current != null && current.version >= version) return;
            var next = new Slot<T>(version, null);
            if (current == null ? slots.putIfAbsent(id, next) == null : slots.replace(id, current, next)) return;
        }
    }

    void clear() { local.invalidateAll(); }

    long localVersion(long id) {
        var slot = local.getIfPresent(id);
        return slot == null ? -1 : slot.version;
    }

    boolean invalidate(long id, long version, String channel, String logicalKey) {
        long floor = version;
        String key = keyPrefix + id;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                long remote = store.invalidate(key, version);
                if (remote < 0 && !store.initializeMissing(key, () -> withPermit(() -> readVersion(id)))) continue;
                floor = Math.max(floor, remote);
                advance(id, floor);
                store.broadcast(channel, logicalKey + ":" + floor);
                return true;
            } catch (RuntimeException failure) {
                // The DB write has committed. Never turn a Redis outage into an apparent write rollback.
                advance(id, floor);
                log.warn("业务缓存提交后失效失败 key={} version={} attempt={}", logicalKey, version, attempt + 1, failure);
            }
        }
        advance(id, floor);
        log.warn("业务缓存失效重试已耗尽 key={} version={}", logicalKey, version);
        return false;
    }
}
