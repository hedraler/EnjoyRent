package com.enjoyrent.infrastructure.cache;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.*;
import org.redisson.client.codec.StringCodec;
import org.redisson.misc.CompletableFutureWrapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;

import static java.util.concurrent.TimeUnit.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证热点锁等待期间的副本进度确认。辅助写入可合并，取锁结果和迟到释放始终由原始锁请求决定。 */
class LockReplicaAckTest {
    private final RedissonClient client = mock();
    private final ScheduledExecutorService timer = mock();
    private final RBatch batch = mock();
    private final RBucketAsync<String> marker = mock();

    /** 模拟一次标记写入批次正常完成，让测试独立控制实际取锁请求的结果。 */
    private void successfulBatch() {
        when(client.createBatch(any(BatchOptions.class))).thenReturn(batch);
        when(batch.<String>getBucket(anyString(), eq(StringCodec.INSTANCE))).thenReturn(marker);
        when(batch.executeAsync()).thenReturn(new CompletableFutureWrapper<>(CompletableFuture.completedFuture(null)));
    }

    /** 确认调度器只登记一次 24 毫秒延时检查，并提取任务供测试主动触发。 */
    private Runnable scheduledOnce() {
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(timer).schedule(task.capture(),eq(24L),eq(MILLISECONDS));
        return task.getValue();
    }

    /** 一百条未完成的取锁请求只写一个短期标记，各自仍保留独立的完成状态和结果。 */
    @Test void oneHundredUnfinishedCommandsShareOneShortLivedMarkerAndKeepTheirOwnResults() {
        successfulBatch();
        var pending = new ArrayList<CompletableFuture<Boolean>>();
        try (var ack = new LockReplicaAck(() -> client,"test:",timer)) {
            for (int i=0; i<100; i++) {
                var future = new CompletableFuture<Boolean>();
                pending.add(future);
                var command = new CompletableFutureWrapper<>(future);
                assertThat(ack.watch(command) == command).isTrue();
            }
            scheduledOnce().run();
            verify(batch).executeAsync();
            verify(batch).getBucket(startsWith("test:lock-replica-ack:"),eq(StringCodec.INSTANCE));
            verify(marker).setAsync("1", Duration.ofSeconds(4));
            assertThat(ack.batches()).isOne();
            assertThat(ack.failures()).isZero();
            assertThat(pending).noneMatch(CompletableFuture::isDone);
            pending.getFirst().complete(false);
            assertThat(pending.getFirst().join()).isFalse();
            verify(timer, times(1)).schedule(any(Runnable.class),anyLong(),any());
        }
    }

    /** 验证已完成的锁请求不启动检查，在调度前完成的请求也不会写入标记。 */
    @Test void immediateAndAlreadyFinishedOperationsDoNotWrite() {
        try (var ack = new LockReplicaAck(() -> client,"test:",timer)) {
            ack.watch(new CompletableFutureWrapper<>(CompletableFuture.completedFuture(true)));
            verifyNoInteractions(timer);
            var pending = new CompletableFuture<Boolean>();
            ack.watch(new CompletableFutureWrapper<>(pending));
            pending.complete(false);
            scheduledOnce().run();
            verifyNoInteractions(client);
            assertThat(ack.batches()).isZero();
        }
    }

    /** 验证关闭辅助组件后已排队的检查不再写入或改变原锁请求的状态。 */
    @Test void shutdownDiscardsOutstandingMarkersWithoutCompletingTheLock() {
        var pending = new CompletableFuture<Boolean>();
        var ack = new LockReplicaAck(() -> client,"test:",timer);
        ack.watch(new CompletableFutureWrapper<>(pending));
        var task = scheduledOnce();
        ack.close();
        task.run();
        verify(timer).shutdownNow();
        verifyNoInteractions(client);
        assertThat(pending.isDone()).isFalse();
    }

    /** 验证辅助请求失败只增加失败计数，调用方仍能收到原始取锁异常。 */
    @Test void auxiliaryRequestFailureNeverOverridesTheOriginalLockFailure() {
        when(client.createBatch(any(BatchOptions.class))).thenThrow(new IllegalStateException("offline"));
        var pending = new CompletableFuture<Boolean>();
        try (var ack = new LockReplicaAck(() -> client,"test:",timer)) {
            var tracked = ack.watch(new CompletableFutureWrapper<>(pending));
            scheduledOnce().run();
            assertThat(ack.failures()).isOne();
            assertThat(pending.isDone()).isFalse();
            var original = new IllegalArgumentException("original");
            pending.completeExceptionally(original);
            assertThatThrownBy(() -> tracked.toCompletableFuture().join()).hasCause(original);
        }
    }

    /** 验证副本确认辅助标记后，未获确认的锁仍会按原期限超时。 */
    @Test void acknowledgedMarkerCannotGrantAnUnacknowledgedLock() {
        successfulBatch();
        assertOriginalDeadline(true, "enjoy-cache", "demo", true);
    }

    /** 验证生产配置、关闭开关或未配置哨兵主组时，均不发起额外的批量写入。 */
    @Test void productionDisabledFlagAndStandaloneNeverStartTheAuxiliaryRequest() {
        assertOriginalDeadline(true, "enjoy-cache", "prod", false);
        assertOriginalDeadline(false, "enjoy-cache", "demo", false);
        assertOriginalDeadline(true, "", "test", false);
        verify(client, never()).createBatch(any(BatchOptions.class));
    }

    /** 模拟锁迟于等待期限才返回成功，核对超时响应、辅助批次数及按原持有者身份执行的解锁。 */
    private void assertOriginalDeadline(boolean enabled, String master, String profile, boolean expectMarker) {
        ObjectProvider<RedissonClient> clients = mock();
        RLock lock = mock();
        when(clients.getObject()).thenReturn(client);
        when(client.getLock("test:load-lock:42")).thenReturn(lock);
        var pending = new CompletableFuture<Boolean>();
        when(lock.tryLockAsync(eq(0L),eq(8L),eq(SECONDS),anyLong()))
                .thenReturn(new CompletableFutureWrapper<>(pending));
        when(lock.unlockAsync(anyLong())).thenReturn(new CompletableFutureWrapper<>(CompletableFuture.completedFuture(null)));
        var guards = new PublicCacheGuards(mock(),clients,Set.of(42L),true,"test:",master);
        var env = new MockEnvironment();
        env.setActiveProfiles(profile);
        guards.configureReplicaAck(env,enabled);
        var metrics = new ArrayList<String>();
        try {
            assertThatThrownBy(() -> guards.rebuild("test:load-lock:42", () -> null, ignored -> null,
                    () -> fail("a marker must never grant a lock"),metrics::add))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(503));
            assertThat(metrics).containsExactly("hotAcquireTimeouts","hotTimeouts");
            assertThat(guards.ackBatches()).isEqualTo(expectMarker ? 1 : 0);
            assertThat(pending.isDone()).isFalse();
            var owner = ArgumentCaptor.forClass(Long.class);
            verify(lock).tryLockAsync(eq(0L),eq(8L),eq(SECONDS),owner.capture());
            verify(lock,never()).unlockAsync(anyLong());
            pending.complete(true);
            verify(lock,timeout(500)).unlockAsync(owner.getValue());
        } finally {
            guards.close();
        }
    }
}
