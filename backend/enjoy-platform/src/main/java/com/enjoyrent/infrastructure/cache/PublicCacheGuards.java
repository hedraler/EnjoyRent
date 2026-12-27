package com.enjoyrent.infrastructure.cache;

import jakarta.annotation.PreDestroy;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.redisson.api.RLock;
import org.redisson.api.RFuture;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerMapping;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 限制公开查询在缓存未命中时的访问频率，并协调多个节点重建热点房源。随机请求的未配置编号不会逐个在 Redis 中创建保护状态。 */
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'${ms.service}'=='promotion' or '${ms.service}'=='property'")
final class PublicCacheGuards {
    private static final Logger log = LoggerFactory.getLogger(PublicCacheGuards.class);
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>("""
            local n = redis.call('INCR',KEYS[1])
            if n == 1 or redis.call('PTTL',KEYS[1]) < 0 then redis.call('EXPIRE',KEYS[1],60) end
            return n
            """, Long.class);
    private static final String COUNTED = PublicCacheGuards.class.getName() + ".counted";
    private static final Set<String> ROUTES = Set.of("/api/properties/{id}", "/api/properties/{id}/social",
            "/api/properties/{id}/comments", "/api/properties/{id}/units/{unitId}", "/api/posts/{id}");
    private final StringRedisTemplate redis;
    private final ObjectProvider<RedissonClient> clients;
    private final Set<Long> hotIds;
    private final boolean rateLimit;
    private final String prefix;
    private final boolean sentinel;
    private LockReplicaAck replicaAck;
    private final AtomicLong owners = new AtomicLong();
    private final Cache<Long, LongAdder> demand = Caffeine.newBuilder().maximumSize(4096)
            .expireAfterWrite(Duration.ofMinutes(1)).build();
    private final ExecutorService polls = Executors.newVirtualThreadPerTaskExecutor();

    /** 设置预置热点、限流开关与业务键前缀，并根据主组配置判断是否使用哨兵。 */
    PublicCacheGuards(StringRedisTemplate redis, ObjectProvider<RedissonClient> clients,
                      @Value("${app.business-cache.hot-ids:}") Set<Long> hotIds,
                      @Value("${app.business-cache.public-miss-limit-enabled:true}") boolean rateLimit,
                      @Value("${app.business-cache.redis-prefix:enjoy-rent:biz:v1:}") String prefix,
                      @Value("${spring.data.redis.sentinel.master:}") String master) {
        this.redis = redis;
        this.clients = clients;
        this.hotIds = Set.copyOf(hotIds);
        this.rateLimit = rateLimit;
        this.prefix = prefix.endsWith(":") ? prefix : prefix + ":";
        this.sentinel = !master.isBlank();
    }

    /** 仅当非生产环境使用哨兵且显式开启开关时，才为锁操作安装副本进度检查。 */
    @Autowired
    void configureReplicaAck(Environment environment,
                             @Value("${app.business-cache.replica-ack-enabled:false}") boolean enabled) {
        if (enabled && sentinel && environment.matchesProfiles("!prod"))
            replicaAck = new LockReplicaAck(clients::getObject, prefix);
    }

    /** 按配置跟踪尚未完成的锁操作，保留原始异步对象和结果。 */
    private <T> RFuture<T> track(RFuture<T> original) {
        return replicaAck == null ? original : replicaAck.watch(original);
    }

    /** 返回本实例发起的副本进度确认批次数，未启用时返回零。 */
    long ackBatches() { return replicaAck == null ? 0 : replicaAck.batches(); }
    /** 返回本实例的副本进度确认失败次数，未启用时返回零。 */
    long ackFailures() { return replicaAck == null ? 0 : replicaAck.failures(); }

    /** 在应用就绪阶段用一次性键提前完成哨兵锁的复制能力协商。即使超过预热等待时间，迟到的锁仍按原持有者释放。 */
    @EventListener(ApplicationReadyEvent.class)
    void prepareLockClient() {
        if (!sentinel) return;
        String key = prefix + "load-lock:startup:" + UUID.randomUUID();
        long owner = owners.decrementAndGet();
        var setup = CompletableFuture.supplyAsync(() -> clients.getObject().getLock(key), polls)
                .thenCompose(lock -> track(lock.tryLockAsync(0, 8, TimeUnit.SECONDS, owner))
                        .thenCompose(acquired -> acquired ? track(lock.unlockAsync(owner)) : CompletableFuture.completedFuture(null)));
        try {
            setup.get(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException | ExecutionException unavailable) {
            // A late acquisition still runs its owner-checked release above. The key belongs to this startup only.
            log.warn("哨兵重建锁预初始化未在就绪窗口内完成，公开请求继续使用 200ms 等待预算");
        }
    }

    /** 在容量和有效期均受限的本地计数器中记录已上架房源的读取需求。 */
    void recordPublishedRead(long id) { demand.get(id, ignored -> new LongAdder()).increment(); }

    /** 识别预置热点和当前统计窗口内已读取至少八次的房源。 */
    boolean hot(long id) {
        var reads = demand.getIfPresent(id);
        return hotIds.contains(id) || (reads != null && reads.sum() >= 8);
    }

    /** 按公开路由和账号或来源地址计数，同一请求只计一次。Redis 不可用时仍由本机并发上限保护主库。 */
    void checkRate() {
        if (!rateLimit || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) return;
        var request = attrs.getRequest();
        String route = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        if (!"GET".equals(request.getMethod()) || !ROUTES.contains(route) || request.getAttribute(COUNTED) != null) return;
        request.setAttribute(COUNTED, Boolean.TRUE);
        var principal = request.getUserPrincipal();
        var jwt = principal instanceof JwtAuthenticationToken token && token.isAuthenticated() ? token : null;
        String caller = jwt != null ? "account:" + jwt.getToken().getSubject() : "ip:" + request.getRemoteAddr();
        String key = prefix + "limit:public-miss:" + route + ":" + digest(caller);
        try {
            Long n = redis.execute(INCREMENT, List.of(key));
            if (n != null && n > (jwt != null ? 120 : 60))
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "公开查询过于频繁，请稍后重试");
        } catch (DataAccessException unavailable) {
            // The per-process bulkhead still bounds primary reads during a Redis outage.
        }
    }

    /** 对调用方标识取 SHA-256 摘要，避免在限流键中直接保存账号或地址。 */
    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** 在同一等待期限内争取热点锁或复用其他节点填充的结果。后台任务只轮询 Redis，回源和安装缓存值留给原请求执行。 */
    <E,T> T rebuild(String lockKey, Supplier<E> probe, java.util.function.Function<E,T> accept,
                    Supplier<T> held, Consumer<String> metric) {
        var lock = clients.getObject().getLock(lockKey);
        long owner = owners.decrementAndGet();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
        try {
            for (;;) {
                var acquisition = track(lock.tryLockAsync(0, 8, TimeUnit.SECONDS, owner));
                boolean acquired;
                try {
                    acquired = await(acquisition, deadline);
                } catch (TimeoutException | InterruptedException late) {
                    metric.accept("hotAcquireTimeouts");
                    // A timed-out command may still reach Redis. This unique logical owner cannot unlock a later lease.
                    acquisition.whenComplete((success, failure) -> {
                        if (Boolean.TRUE.equals(success)) {
                            metric.accept("lateHotLeases");
                            track(lock.unlockAsync(owner));
                        }
                    });
                    throw late;
                }
                if (acquired) {
                    metric.accept("hotLocks");
                    try { return held.get(); }
                    finally { release(lock, owner, metric); }
                }
                long delay = Math.min(deadline - System.nanoTime(),
                        TimeUnit.MILLISECONDS.toNanos(ThreadLocalRandom.current().nextInt(20, 51)));
                if (delay <= 0) throw new TimeoutException();
                TimeUnit.NANOSECONDS.sleep(delay);
                var read = polls.submit(probe::get);
                E entry;
                try { entry = await(read, deadline); }
                finally { read.cancel(true); }
                T hit = accept.apply(entry);
                if (hit != null) return hit;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw busy();
        } catch (TimeoutException exhausted) {
            metric.accept("hotTimeouts");
            throw busy();
        } catch (RedisException unavailable) {
            throw new VersionedRedisStore.Unavailable(unavailable);
        }
    }

    /** 仅等待距离统一截止时间剩余的时长，并向调用方传递异步操作中的运行时异常。 */
    private static <T> T await(Future<T> future, long deadline) throws TimeoutException, InterruptedException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new TimeoutException();
        try { return future.get(remaining, TimeUnit.NANOSECONDS); }
        catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException(failure.getCause());
        }
    }

    /** 按本次逻辑持有者释放锁，记录超出租约或释放失败的次数。 */
    private void release(RLock lock, long owner, Consumer<String> metric) {
        try { track(lock.unlockAsync(owner)).toCompletableFuture().join(); }
        catch (RuntimeException failure) {
            metric.accept("lockReleaseFailures");
            log.warn("热点重建锁已到期或释放失败 key={}", lock.getName(), failure);
        }
    }

    /** 将热点等待超时或中断映射为提示重试的 HTTP 503 响应。 */
    private static ResponseStatusException busy() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "该房源正在更新，请重试");
    }

    /** 应用退出时停止副本进度检查，取消后台轮询任务。 */
    @PreDestroy void close() {
        if (replicaAck != null) replicaAck.close();
        polls.shutdownNow();
    }
}
