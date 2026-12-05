package com.enjoyrent.catalog.cache;

import com.enjoyrent.infrastructure.cache.RedisIdBloom;
import com.enjoyrent.infrastructure.cache.IdBloomReconciler;
import com.enjoyrent.infrastructure.cache.PropertyBloomIndex;
import com.enjoyrent.infrastructure.cache.RedissonPropertyBloom;
import com.enjoyrent.infrastructure.cache.CacheMasterFence;
import org.redisson.api.RedissonClient;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jmx.export.annotation.ManagedAttribute;
import org.springframework.jmx.export.annotation.ManagedOperation;
import org.springframework.jmx.export.annotation.ManagedResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** 用独立短事务探测全部已分配候选号的写者是否结束；释放标记锁后才扫描新的主库快照。 */
@Component
@ManagedResource(objectName = "com.enjoyrent.cache:type=PropertyIdBloom")
@EnableConfigurationProperties(PropertyIdBloom.Settings.class)
public class PropertyIdBloom {
    private static final Logger log = LoggerFactory.getLogger(PropertyIdBloom.class);
    private final PropertyBloomIndex bitmap;
    public enum Mode { BYPASS, SHADOW, ENFORCE, LEGACY }
    @ConfigurationProperties("app.cache.property-bloom")
    public record Settings(boolean enabled, Mode mode, @DefaultValue("true") boolean maintenanceEnabled,
            @DefaultValue("60000") long intervalMs, @DefaultValue("256") int batchSize,
            @DefaultValue("100000") long expectedInsertions, @DefaultValue("0.01") double probability,
            @DefaultValue("30m") Duration buildLease, @DefaultValue("10m") Duration retireGrace,
            @DefaultValue("119816") int bitmapBytes, @DefaultValue("7") int hashes) {
        Mode effectiveMode() { return mode == null ? (enabled ? Mode.ENFORCE : Mode.BYPASS) : mode; }
    }
    private final IdBloomReconciler reconciler;
    private final Mode mode;
    private final boolean scheduled;
    private final long delayMs;
    private ScheduledExecutorService worker;
    private final LongAdder reads = new LongAdder(), excluded = new LongAdder(), possible = new LongAdder();
    private final LongAdder membershipNanos = new LongAdder();
    private final LongAdder disabled = new LongAdder(), outside = new LongAdder(), unready = new LongAdder();
    private final LongAdder paused = new LongAdder(), unavailable = new LongAdder();
    private final LongAdder shadowCompared = new LongAdder(), shadowFalseNegative = new LongAdder(), shadowFalsePositive = new LongAdder();

    @Autowired
    public PropertyIdBloom(StringRedisTemplate redis, JdbcTemplate db, PlatformTransactionManager tx,
                           Environment env, Settings settings, ObjectProvider<RedissonClient> redisson, CacheMasterFence fence) {
        this(index(redis, env, settings, redisson, fence), db, tx, settings.effectiveMode(),
                settings.maintenanceEnabled(), settings.intervalMs(), settings.batchSize());
    }

    private static PropertyBloomIndex index(StringRedisTemplate redis, Environment env, Settings s,
                                             ObjectProvider<RedissonClient> redisson, CacheMasterFence fence) {
        String prefix = env.getProperty("app.business-cache.redis-prefix", "enjoy-rent:biz:v1:");
        if (s.effectiveMode() == Mode.LEGACY) {
            if (!env.getProperty("spring.data.redis.sentinel.master", "").isBlank())
                throw new IllegalArgumentException("哨兵拓扑不可使用未绑定主节点的原生代");
            return new RedisIdBloom(redis, (prefix.endsWith(":") ? prefix : prefix + ":") + "{bf:property}", s.bitmapBytes(), s.hashes());
        }
        return new RedissonPropertyBloom(redisson::getObject, fence, redis, prefix, s.expectedInsertions(),
                s.probability(), s.buildLease(), s.retireGrace());
    }

    /** Retains the standalone v1 constructor for existing callers. */
    public PropertyIdBloom(StringRedisTemplate redis, JdbcTemplate db, PlatformTransactionManager tx,
            String prefix, boolean enabled, boolean scheduled, long delayMs, int batchSize, int bytes, int hashes) {
        this(new RedisIdBloom(redis, (prefix.endsWith(":") ? prefix : prefix + ":") + "{bf:property}", bytes, hashes),
                db, tx, enabled ? Mode.LEGACY : Mode.BYPASS, scheduled, delayMs, batchSize);
    }

    public PropertyIdBloom(PropertyBloomIndex bitmap, JdbcTemplate db, PlatformTransactionManager tx, Mode mode,
                    boolean scheduled, long delayMs, int batchSize) {
        if (batchSize < 1 || batchSize > 1024 || delayMs < 1) throw new IllegalArgumentException("非法房源 ID 扫描参数");
        this.bitmap = bitmap;
        this.reconciler = new IdBloomReconciler(IdBloomReconciler.Dataset.PROPERTY, bitmap, db, tx, batchSize);
        this.mode = mode;
        this.scheduled = scheduled;
        this.delayMs = delayMs;

    }

    public boolean definitelyAbsent(long id) {
        if (mode == Mode.BYPASS || mode == Mode.SHADOW) { disabled.increment(); return false; }
        reads.increment();
        long start = System.nanoTime();
        try {
            switch (bitmap.check(id)) {
                case ABSENT -> { excluded.increment(); return true; }
                case POSSIBLE -> possible.increment();
                case OUTSIDE -> outside.increment();
                case PAUSED -> paused.increment();
                case UNREADY -> unready.increment();
            }
        } catch (RuntimeException e) {
            unavailable.increment();
        } finally {
            membershipNanos.add(System.nanoTime() - start);
        }
        return false;
    }

    public record Created(long id) {}

    /** Observe the primary query already admitted by the shared fallback budget. */
    public void observePrimary(long id, boolean exists) {
        if (mode != Mode.SHADOW) return;
        try {
            var decision = bitmap.check(id);
            if (decision == PropertyBloomIndex.Decision.ABSENT || decision == PropertyBloomIndex.Decision.POSSIBLE) {
                shadowCompared.increment();
                if (decision == PropertyBloomIndex.Decision.ABSENT && exists) {
                    shadowFalseNegative.increment();
                    log.error("房源 {} 在主库存在，影子代判否错误", id);
                } else if (decision == PropertyBloomIndex.Decision.POSSIBLE && !exists) shadowFalsePositive.increment();
            }
        } catch (RuntimeException failure) { unavailable.increment(); }
    }

    public boolean confirmCreated(long id) {
        return mode != Mode.BYPASS && bitmap instanceof RedissonPropertyBloom v2 && v2.confirmCreated(id);
    }

    @TransactionalEventListener
    public void afterCreate(Created event) {
        if (mode == Mode.BYPASS) return;
        try {
            bitmap.created(event.id());
        } catch (RuntimeException e) {
            log.warn("房源 {} 的提交后位图补录失败，将在核对时重试", event.id(), e);
        }
    }

    @PostConstruct
    void start() {
        if (mode == Mode.BYPASS || !scheduled) return;
        worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("property-bloom-check").factory());
        worker.scheduleWithFixedDelay(() -> {
            try { reconcile(); }
            catch (RuntimeException e) { log.warn("房源 ID 核对未发布，本轮将在下次调度重试", e); }
        }, 0, delayMs, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() { if (worker != null) worker.shutdownNow(); }

    @ManagedAttribute public String getMode() { return mode.name(); }
    @ManagedAttribute public String getCounters() { return metrics().toString(); }
    @ManagedOperation public boolean reconcile() { return checkRange(false); }
    @ManagedOperation public boolean rebuild() { return checkRange(true); }
    @ManagedOperation public String pauseForImport() { return bitmap.pauseForImport(); }
    @ManagedOperation public boolean resumeAfterImport(String token) { return bitmap.resumeAfterImport(token); }

    private boolean checkRange(boolean forceRebuild) {
        return mode != Mode.BYPASS && reconciler.run(forceRebuild);
    }

    public record Metrics(long redisReads, long excluded, long possible, long bypassed, long disabled,
                          long outside, long unready, long paused, long unavailable, long lockConflicts, long observedLag,
                          long membershipNanos, long shadowCompared, long shadowFalseNegative, long shadowFalsePositive) {}
    public Metrics metrics() {
        long off = disabled.sum(), range = outside.sum(), bad = unready.sum(), importing = paused.sum(), down = unavailable.sum();
        return new Metrics(reads.sum(), excluded.sum(), possible.sum(), off+range+bad+importing+down,
                off, range, bad, importing, down, reconciler.lockConflicts(), reconciler.observedLag(), membershipNanos.sum(),
                shadowCompared.sum(), shadowFalseNegative.sum(), shadowFalsePositive.sum());
    }
}
