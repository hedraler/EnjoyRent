package com.enjoyrent.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** 按区域路由的业务缓存读取入口。每个实例、每个区域各有一个 Caffeine LoadingCache。 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'${ms.service}'=='promotion' or '${ms.service}'=='property'")
public final class BusinessCache implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(BusinessCache.class);

    private final Map<String, Region<?>> regions;
    private final StringRedisTemplate redis;
    private final Semaphore fallbackPermits;
    public enum Mode { DIRECT, REDIS, TWO_LEVEL }
    private final Mode mode;
    private final boolean invalidateInDirect;
    private final VersionedRedisStore store;
    private final String channel;
    private final Map<String, VersionedCacheLoader<?>> versionedLoaders;
    private final String prefix;
    private PublicCacheGuards guards;
    private CacheMasterFence fence;
    private record Epoch(String token, Map<String, VersionedRegion<?>> regions) {}
    private volatile Epoch epoch;
    private volatile Epoch lastTrusted;
    private final ConcurrentHashMap<String, Long> pendingInvalidations = new ConcurrentHashMap<>();
    private boolean warmup;
    private final Cache<Long, LongAdder> recent = Caffeine.newBuilder().maximumSize(1024)
            .expireAfterWrite(Duration.ofMinutes(5)).build();
    private ScheduledExecutorService warmer;
    private ScheduledExecutorService repair;
    private final Map<String, LongAdder> counters = new HashMap<>();
    private CacheInvalidationSubscription subscription;

    public BusinessCache(Map<String, BusinessCacheLoader<?>> loaders, StringRedisTemplate redis,
                         String redisPrefix, int maxFallbackLoads) {
        this(loaders, Map.of(), redis, redisPrefix, maxFallbackLoads, Mode.TWO_LEVEL);
    }

    public BusinessCache(Map<String, BusinessCacheLoader<?>> loaders, Map<String, VersionedCacheLoader<?>> versionedLoaders,
                         StringRedisTemplate redis, String redisPrefix, int maxFallbackLoads, Mode mode) {
        this(loaders, versionedLoaders, redis, redisPrefix, maxFallbackLoads, mode, true);
    }

    @Autowired
    public BusinessCache(Map<String, BusinessCacheLoader<?>> loaders, Map<String, VersionedCacheLoader<?>> versionedLoaders,
                         StringRedisTemplate redis,
                         @Value("${app.business-cache.redis-prefix:enjoy-rent:biz:v1:}") String redisPrefix,
                         @Value("${app.business-cache.max-fallback-loads:2}") int maxFallbackLoads,
                         @Value("${app.business-cache.mode:TWO_LEVEL}") Mode mode,
                         @Value("${app.business-cache.invalidate-in-direct:true}") boolean invalidateInDirect) {
        if (redisPrefix.isBlank()) throw new IllegalArgumentException("业务缓存 Redis 前缀不能为空");
        if (maxFallbackLoads < 1) throw new IllegalArgumentException("Redis 故障回源并发数必须为正数");
        this.redis = redis;
        this.mode = mode;
        this.invalidateInDirect = invalidateInDirect;
        this.fallbackPermits = new Semaphore(maxFallbackLoads);

        this.prefix = redisPrefix.endsWith(":") ? redisPrefix : redisPrefix + ":";
        var registered = new HashMap<String, Region<?>>();
        loaders.forEach((name, loader) -> {
            if (name.isBlank() || name.contains(":")) throw new IllegalArgumentException("非法缓存区域名：" + name);
            registered.put(name, register(loader, prefix + name + ":"));
        });
        this.regions = Map.copyOf(registered);
        this.channel = prefix + "invalidate";
        for (String metric : List.of("requests", "l1Reads", "l1Hits", "l2Reads", "l2Hits", "redisCommands",
                "sourceReads", "versionReads", "fallbacks", "conflicts", "capacityRejects", "hotLocks",
                "hotTimeouts", "hotAcquireTimeouts", "lateHotLeases", "lockReleaseFailures"))
            counters.put(metric, new LongAdder());
        this.store = new VersionedRedisStore(redis, counters.get("redisCommands")::add);
        this.versionedLoaders = Map.copyOf(versionedLoaders);
        this.epoch = new Epoch("", registerVersioned(store, prefix));
    }

    @Autowired
    void configureRegisteredRegions(ObjectProvider<PublicCacheGuards> guardBeans, ObjectProvider<CacheMasterFence> fenceBeans,
                             @Value("${app.business-cache.warmup-enabled:false}") boolean warmup) {
        if (versionedLoaders.isEmpty()) return;
        // A standalone DIRECT-only context can opt out of all Redis infrastructure.
        if (mode == Mode.DIRECT && !invalidateInDirect)
            configureProtection(guardBeans.getIfAvailable(), fenceBeans.getIfAvailable(), false);
        else
            configureProtection(guardBeans.getObject(), fenceBeans.getObject(), warmup);
    }

    void configureProtection(PublicCacheGuards guards, CacheMasterFence fence, boolean warmup) {
        this.guards = guards;
        this.fence = fence;
        this.warmup = warmup;
        epoch = new Epoch("", registerVersioned(store, prefix));
    }

    private Map<String, VersionedRegion<?>> registerVersioned(VersionedRedisStore scoped, String namespace) {
        var newRegions = new HashMap<String, VersionedRegion<?>>();
        versionedLoaders.forEach((name, loader) -> {
            if (name.isBlank() || name.contains(":") || regions.containsKey(name))
                throw new IllegalArgumentException("非法或重复的缓存区域：" + name);
            newRegions.put(name, new VersionedRegion<>(loader, scoped, namespace + name + ":", mode,
                    fallbackPermits, metric -> counters.get(metric).increment(), guards, namespace + "load-lock:" + name + ":"));
        });
        return Map.copyOf(newRegions);
    }

    /** Public detail endpoints without an object cache share the same primary-read budget. */
    public <T> T readPublicPrimary(java.util.function.Supplier<T> load) {
        if (guards != null) guards.checkRate();
        if (!fallbackPermits.tryAcquire()) {
            counters.get("capacityRejects").increment();
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "公开查询繁忙，请重试");
        }
        try { return load.get(); }
        finally { fallbackPermits.release(); }
    }

    /** A read captures an immutable namespace. A late fill can write only within that same epoch. */
    private Epoch currentEpoch() {
        if (fence == null || !fence.managed()) return epoch;
        // Parallel HTTP readers share an in-flight Sentinel quorum check instead of queueing behind it.
        var observed = epoch;
        var permit = fence.current();
        if (permit.isEmpty()) {
            synchronized (this) {
                if (epoch == observed && !observed.token().isEmpty())
                    epoch = new Epoch("", registerVersioned(store, prefix));
            }
            return null;
        }
        var trusted = permit.get();
        synchronized (this) {
            if (trusted.token().equals(epoch.token())) return epoch;
            if (epoch != observed) return null;
            String namespace = prefix + "epoch:" + trusted.token() + ":";
            epoch = new Epoch(trusted.token(), registerVersioned(store.forMaster(trusted.runId()), namespace));
            lastTrusted = epoch;
            return epoch;
        }
    }

    /** 逻辑 key 的格式为「区域名:业务标识」，业务标识本身可以含冒号。 */
    public Object get(String key) {
        Objects.requireNonNull(key, "缓存 key 不能为空");
        int separator = key.indexOf(':');
        if (separator <= 0) throw new IllegalArgumentException("缓存 key 缺少区域名或业务标识");
        String name = key.substring(0, separator);
        String entryKey = key.substring(separator + 1);
        if (entryKey.isBlank()) throw new IllegalArgumentException("缓存 key 缺少业务标识");
        if (versionedLoaders.containsKey(name)) {
            long id = VersionedRegion.parseId(entryKey);
            var selected = currentEpoch();
            if (selected == null) return epoch.regions().get(name).direct(id);
            Object result = selected.regions().get(name).get(id);
            if (fence != null && fence.managed() && currentEpoch() != selected)
                return epoch.regions().get(name).direct(id);
            if (result != null && "property.public".equals(name)) {
                if (guards != null) guards.recordPublishedRead(id);
                if (warmup) recent.get(id, ignored -> new LongAdder()).increment();
            }
            return result;
        }
        Region<?> region = regions.get(name);
        if (region == null) throw new IllegalArgumentException("未注册的缓存区域：" + name);
        return region.get(entryKey);
    }

    /** Register the committed row version in the same transaction as the business mutation. */
    public void invalidateAfterCommit(String key, long version) {
        var invalidate = invalidation(key, version);
        if (mode == Mode.DIRECT && !invalidateInDirect) return;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { invalidate.getAsBoolean(); }
            });
        } else {
            if (TransactionSynchronizationManager.isActualTransactionActive())
                throw new IllegalStateException("缓存失效需要事务提交同步");
            invalidate.getAsBoolean();
        }
    }

    /** 消息组仅在 Redis 已按版本失效、本机已推进并且 Pub/Sub 已发布时确认。 */
    public boolean confirmInvalidation(String key, long version) {
        return invalidation(key, version).getAsBoolean();
    }

    private java.util.function.BooleanSupplier invalidation(String key, long version) {
        int separator = key.indexOf(':');
        if (separator <= 0 || version < 0) throw new IllegalArgumentException("失效键或版本非法");
        String name = key.substring(0, separator);
        if (!versionedLoaders.containsKey(name)) throw new IllegalArgumentException("未注册的版本化缓存区域");
        long id = VersionedRegion.parseId(key.substring(separator + 1));
        return () -> applyInvalidation(name, id, key, version);
    }

    private boolean applyInvalidation(String name, long id, String key, long version) {
        var selected = currentEpoch();
        boolean trusted = selected != null;
        // Revocation gates reads. On a quorum outage a monotonic write to the last *physical*
        // master can still protect peers that have not observed the outage.
        if (selected == null) selected = lastTrusted;
        if (selected != null) {
            String logical = selected.token().isEmpty() ? key : selected.token() + "|" + key;
            if (selected.regions().get(name).invalidate(id, version, channel, logical) && trusted) {
                pendingInvalidations.computeIfPresent(key, (ignored, floor) -> floor <= version ? null : floor);
                return true;
            }
        }
        pendingInvalidations.merge(key, version, Math::max);
        return false;
    }

    private void repairInvalidations() {
        int batch = 0;
        for (var entry : pendingInvalidations.entrySet()) {
            String key = entry.getKey();
            int separator = key.indexOf(':');
            try {
                applyInvalidation(key.substring(0, separator), VersionedRegion.parseId(key.substring(separator + 1)),
                        key, entry.getValue());
            } catch (RuntimeException unavailable) {
                log.warn("重试房源缓存失效失败 key={}", key, unavailable);
            }
            if (++batch == 32) break;
        }
    }

    @PostConstruct
    public synchronized void startSubscription() {
        if (repair == null && !versionedLoaders.isEmpty() && (mode != Mode.DIRECT || invalidateInDirect)) {
            repair = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("property-invalidation-retry").factory());
            repair.scheduleWithFixedDelay(this::repairInvalidations, 1, 1, TimeUnit.SECONDS);
        }
        if (mode != Mode.DIRECT && !versionedLoaders.isEmpty() && subscription == null) {
            subscription = new CacheInvalidationSubscription(Objects.requireNonNull(redis.getConnectionFactory()),
                    channel, () -> epoch.regions().values().forEach(VersionedRegion::clear), this::onInvalidation);
            if (warmup && versionedLoaders.containsKey("property.public")) {
                warmer = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("property-warmup").factory());
                scheduleWarmup();
            }
        }
    }

    private void scheduleWarmup() {
        warmer.schedule(() -> {
            try {
                var selected = currentEpoch();
                if (selected == null) return;
                var batch = recent.asMap().entrySet().stream()
                        .sorted(Comparator.comparingLong((Map.Entry<Long, LongAdder> e) -> e.getValue().sum()).reversed())
                        .limit(4).map(Map.Entry::getKey).toList();
                for (long id : batch) {
                    if (currentEpoch() != selected) break;
                    try {
                        if (selected.regions().get("property.public").get(id) == null) recent.invalidate(id);
                    } catch (RuntimeException unavailable) { break; }
                }
            } finally { if (!warmer.isShutdown()) scheduleWarmup(); }
        }, ThreadLocalRandom.current().nextLong(8_000, 15_001), TimeUnit.MILLISECONDS);
    }

    private void onInvalidation(String message) {
        var selected = currentEpoch();
        if (selected == null) return;
        if (!selected.token().isEmpty()) {
            String header = selected.token() + "|";
            if (!message.startsWith(header)) return;
            message = message.substring(header.length());
        }
        String[] parts = message.split(":", -1);
        if (parts.length != 3) return;
        var region = selected.regions().get(parts[0]);
        if (region == null) return;
        try {
            long id = VersionedRegion.parseId(parts[1]);
            long version = Long.parseLong(parts[2]);
            if (version >= 0) region.advance(id, version);
        } catch (IllegalArgumentException invalid) {
            log.warn("忽略格式错误的缓存失效通知");
        }
    }

    public synchronized boolean subscriptionReady() { return subscription != null && subscription.ready(); }

    // Used by the concurrency tests to place the latch after a real subscription callback.
    long localVersion(String region, long id) { return epoch.regions().get(region).localVersion(id); }

    @Override @PreDestroy
    public synchronized void close() {
        if (warmer != null) warmer.shutdownNow();
        if (repair != null) repair.shutdownNow();
        if (subscription != null) {
            subscription.close();
            subscription = null;
        }
        store.close();
    }

    /** Cumulative per-instance counters; Redis script invocations count as one logical command. */
    public Map<String, Long> metrics() {
        var snapshot = new HashMap<String, Long>();
        counters.forEach((name, counter) -> snapshot.put(name, counter.sum()));
        return Map.copyOf(snapshot);
    }

    private record Region<T>(BusinessCacheLoader<T> loader, LoadingCache<String, T> local) {
        T get(String entryKey) {
            loader.validateEntryKey(entryKey);
            return local.get(entryKey);
        }
    }

    private <T> Region<T> register(BusinessCacheLoader<T> loader, String keyPrefix) {
        LoadingCache<String, T> local = loader.localPolicy().build(
                entryKey -> load(loader, entryKey, keyPrefix + entryKey));
        return new Region<>(loader, local);
    }

    private <T> T load(BusinessCacheLoader<T> loader, String entryKey, String redisKey) {
        T cached;
        try {
            cached = loader.readRedis(redis, redisKey);
        } catch (RedisConnectionFailureException | QueryTimeoutException unavailable) {
            if (!fallbackPermits.tryAcquire()) throw unavailable;
            try {
                return loader.loadSource(entryKey);
            } finally {
                fallbackPermits.release();
            }
        }
        if (cached != null) return cached;

        T value = loader.loadSource(entryKey);
        if (value != null) {
            try {
                loader.writeRedis(redis, redisKey, value);
            } catch (RuntimeException failure) {
                log.warn("业务缓存回填 Redis 失败", failure);
            }
        }
        return value;
    }
}
