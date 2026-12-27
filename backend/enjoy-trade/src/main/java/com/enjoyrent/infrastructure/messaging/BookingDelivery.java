package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.infrastructure.worker.WorkerOnly;

import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.booking.mq.BookingMq;
import com.enjoyrent.booking.mq.BookingOutbox.Task;
import jakarta.annotation.PreDestroy;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** 预约两项出站任务的提交后投递与恢复。同一进程明确收到 Broker 确认后，只允许继续回写该项数据库状态。 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnProperty(name = "app.booking.mq-enabled", havingValue = "true")
@WorkerOnly
public class BookingDelivery {
    private final BookingOutbox outbox;
    private final MessageSqlStep sql;
    private final BookingMq mq;
    private final Set<Task> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<Task> confirmed = ConcurrentHashMap.newKeySet();
    private final ExecutorService notices = workers("booking-notice-");
    private final ExecutorService timeouts = workers("booking-timeout-");
    private final ExecutorService recovery = Executors.newFixedThreadPool(2,
            Thread.ofPlatform().daemon().name("booking-recover-", 1).factory());

    /** 为两项工作分别分配有界队列，让其中一项的拥堵不影响另一项入队。 */
    private static ExecutorService workers(String name) {
        return new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(256),
                Thread.ofPlatform().daemon().name(name, 1).factory(), new ThreadPoolExecutor.AbortPolicy());
    }

    /** 仅在接受事务成功提交后分别入队，任务拒绝由各自的告警和持久化待办承接。 */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void afterCommit(BookingOutbox.Accepted accepted) {
        if (accepted.operationEventId() != null) {
            enqueue(new Task(accepted.bookingId(), accepted.operationEventId()));
        }
        enqueue(new Task(accepted.bookingId(), null));
    }

    /** 为一个任务安排投递；满队列时记录该事件并返回失败供运维重试。 */
    private boolean enqueue(Task task) {
        try {
            (task.isNotice() ? notices : timeouts).execute(() -> {
                // 首次连接前不占用 inFlight，避免与就绪恢复同时命中时遗漏已提交的任务。
                if (mq.isReady()) {
                    deliver(task);
                } else {
                    log.info("BOOKING_WAITING_FOR_MQ bookingId={} eventId={} kind={}",
                            task.bookingId(), task.key(), task.kind());
                }
            });
            return true;
        } catch (RejectedExecutionException failure) {
            log.error("BOOKING_DELIVERY_FAILED bookingId={} eventId={} kind={} step=enqueue attempts=0",
                    task.bookingId(), task.key(), task.isNotice() ? "NOTICE" : "TIMEOUT", failure);
            return false;
        }
    }

    /** 运维按完整事件 Key 唤醒指定任务；已经标记完成的任务会幂等退出。 */
    public boolean replay(String key) {
        return enqueue(outbox.find(key));
    }

    /** 一个任务完成一次读取、一次网络发送和一次独立回写，SQL 步骤各自持有重试预算。 */
    void deliver(Task task) {
        if (!inFlight.add(task)) {
            return;
        }
        String step = "load";
        int sends = 0;
        try {
            if (!confirmed.contains(task)) {
                var delivery = sql.run(task, step, () -> outbox.load(task));
                if (delivery.sent()) {
                    return;
                }
                step = "send";
                sends++;
                String messageId = mq.send(task, delivery);
                confirmed.add(task);
                log.info("{} id={} key={} target={}",
                        task.isNotice() ? "BOOKING_ACCEPTED_SENT" : "BOOKING_TIMEOUT_SENT",
                        messageId, task.key(), delivery.deadline());
            }
            step = "mark-sent";
            sql.run(task, step, () -> {
                outbox.markSent(task);
                return null;
            });
            confirmed.remove(task);
        } catch (Exception failure) {
            log.error("BOOKING_DELIVERY_FAILED bookingId={} eventId={} kind={} step={} sendAttempts={} brokerConfirmed={}",
                    task.bookingId(), task.key(), task.isNotice() ? "NOTICE" : "TIMEOUT", step,
                    sends, confirmed.contains(task), failure);
        } finally {
            inFlight.remove(task);
        }
    }

    /** Broker 首次就绪后分别恢复两类待办，独立于业务到期定时器。 */
    @EventListener(RocketMqClients.Ready.class)
    public void ready() {
        recovery.execute(() -> recover(true));
        recovery.execute(() -> recover(false));
    }

    /** 在启动时确定的主键范围内单向翻页，单条发送失败仍处理本页的其他记录。 */
    void recover(boolean notice) {
        long after = 0;
        try {
            long upper = outbox.highWatermark();
            while (after < upper && !Thread.currentThread().isInterrupted()) {
                var page = outbox.pending(notice, after, upper);
                if (page.isEmpty()) {
                    return;
                }
                for (Task task : page) {
                    deliver(task);
                    after = task.bookingId();
                }
            }
        } catch (RuntimeException failure) {
            log.error("BOOKING_RECOVERY_FAILED notice={} lastBookingId={} step=read-page", notice, after, failure);
        }
    }

    /** 停止本实例的后台任务；已经提交的数据库待办可在下次启动恢复。 */
    @PreDestroy
    public void close() {
        notices.shutdownNow();
        timeouts.shutdownNow();
        recovery.shutdownNow();
    }
}
