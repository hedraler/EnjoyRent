package com.enjoyrent.infrastructure.cache;

import org.redisson.api.BatchOptions;
import org.redisson.api.RFuture;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * 辅助本地哨兵环境下的锁操作等待副本确认。
 * Redis 7.4 中，流水线写入与 WAITAOF 可能错过首次落盘回报。
 * 通过独立的短期标记和 WAIT 请求副本再次报告进度，锁结果始终由原始 Redisson 操作决定。
 */
final class LockReplicaAck implements AutoCloseable {
    static final Duration MARKER_TTL = Duration.ofSeconds(4);
    private final Supplier<RedissonClient> clients;
    private final String marker;
    private final ScheduledExecutorService timer;
    private final LongAdder batches = new LongAdder();
    private final LongAdder failures = new LongAdder();
    private List<RFuture<?>> pending = new ArrayList<>();
    private boolean closed;

    /** 创建专用的单线程守护定时器，将同期尚未完成的锁操作合并检查。 */
    LockReplicaAck(Supplier<RedissonClient> clients, String prefix) {
        this(clients, prefix, Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon(true).name("cache-lock-replica-ack").factory()));
    }

    /** 保存延迟检查所需的客户端与定时器，并为当前实例分配独立的短期标记键。 */
    LockReplicaAck(Supplier<RedissonClient> clients, String prefix, ScheduledExecutorService timer) {
        this.clients = clients;
        this.marker = prefix + "lock-replica-ack:" + UUID.randomUUID();
        this.timer = timer;
    }

    /** 每批仅安排一次延迟检查，多个锁共用实例标记。始终返回传入的异步结果，不代替原请求判定成功。 */
    synchronized <T> RFuture<T> watch(RFuture<T> original) {
        if (!closed && !original.isDone()) {
            pending.add(original);
            if (pending.size() == 1) timer.schedule(this::requestAck, 24, TimeUnit.MILLISECONDS);
        }
        return original;
    }

    /** 仍有未完成操作时短暂写入标记并请求两个副本确认，批次失败只计数，不重试或改写锁结果。 */
    private void requestAck() {
        List<RFuture<?>> group;
        synchronized (this) {
            if (closed) return;
            group = pending;
            pending = new ArrayList<>();
        }
        if (group.stream().allMatch(Future::isDone)) return;
        try {
            var batch = clients.get().createBatch(BatchOptions.defaults()
                    .sync(2, Duration.ofMillis(75)).retryAttempts(0).responseTimeout(250, TimeUnit.MILLISECONDS));
            batch.getBucket(marker, StringCodec.INSTANCE).setAsync("1", MARKER_TTL);
            if (group.stream().allMatch(Future::isDone)) {
                batch.discardAsync();
                return;
            }
            batches.increment();
            batch.executeAsync().whenComplete((ignored, failure) -> {
                if (failure != null) failures.increment();
            });
        } catch (RuntimeException unavailable) {
            // The original Redisson operation retains its own deadline and replica checks.
            failures.increment();
        }
    }

    /** 返回已发起的副本进度确认批次数，已全部完成而跳过的批次不计入。 */
    long batches() { return batches.sum(); }
    /** 统计创建或执行副本确认批次时发生的异常。 */
    long failures() { return failures.sum(); }

    /** 停止接收新的锁操作，清空待检查列表并关闭定时器。 */
    @Override public synchronized void close() {
        closed = true;
        pending.clear();
        timer.shutdownNow();
    }
}
