package com.enjoyrent.catalog.cache;

import com.enjoyrent.catalog.cache.PropertyCreatedOutbox.Fact;
import com.enjoyrent.catalog.cache.PropertyCreatedOutbox.Task;
import com.enjoyrent.infrastructure.messaging.MessageSqlStep;
import com.enjoyrent.infrastructure.messaging.RocketMqClients;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.*;

@Component
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.cache.property-events.enabled", havingValue = "true")
public class PropertyCreatedDelivery {
    private static final String TAG = "PROPERTY_CREATED_V1";
    private final PropertyCreatedOutbox outbox;
    private final MessageSqlStep sql;
    private final RocketMqClients clients;
    private final PropertyIdBloom bloom;
    private final ObjectMapper json;
    @Value("${app.cache.property-events.topic:enjoy-rent-property-events}") private String topic;
    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(512), Thread.ofPlatform().daemon().name("property-outbox-", 1).factory());

    @TransactionalEventListener
    public void afterCommit(PropertyIdBloom.Created event) {
        if (clients.isReady()) enqueue(() -> send(new Task(event.id()), false));
    }

    @EventListener(RocketMqClients.Ready.class)
    public void ready() {
        enqueue(() -> {
            long cursor = 0;
            long high = outbox.highWatermark();
            while (cursor < high && !Thread.currentThread().isInterrupted()) {
                var page = outbox.pending(cursor, high);
                if (page.isEmpty()) return;
                for (var item : page) {
                    send(item.task(), false);
                    cursor = item.sequence();
                }
            }
        });
    }

    public boolean replay(long propertyId) {
        Task task = new Task(propertyId);
        outbox.load(task);
        return clients.isReady() && enqueue(() -> send(task, true));
    }

    private boolean enqueue(Runnable work) {
        try {
            worker.execute(() -> {
                try { work.run(); }
                catch (RuntimeException failure) { log.error("PROPERTY_OUTBOX_TASK_FAILED", failure); }
            });
            return true;
        } catch (RejectedExecutionException busy) {
            log.error("PROPERTY_OUTBOX_QUEUE_FULL pending rows are retained");
            return false;
        }
    }

    void send(Task task, boolean replay) {
        try {
            var delivery = sql.run(task, "load", () -> outbox.load(task));
            if (delivery.sent() && !replay) return;
            clients.sendJson(topic, TAG, task.key(), delivery.fact());
            sql.run(task, "mark-sent", () -> { outbox.markSent(task); return null; });
        } catch (Exception failure) {
            log.error("PROPERTY_OUTBOX_SEND_FAILED key={}", task.key(), failure);
        }
    }

    @Bean
    public RocketSubscription propertyCreatedSubscription(
            @Value("${app.cache.property-events.group:enjoy-rent-property-bloom-v2}") String group) {
        return new RocketSubscription(topic, TAG, group, "PROPERTY_BLOOM_CONFIRMED", this::receive);
    }

    boolean receive(String key, byte[] body) {
        Fact fact = json.readValue(body, Fact.class);
        Task task = new Task(fact.propertyId());
        if (!task.key().equals(key) || !key.equals(fact.eventId()) || !PropertyCreatedOutbox.TYPE.equals(fact.eventType())
                || fact.schemaVersion() != 1) throw new IllegalArgumentException("无效的房源创建事件");
        var stored = sql.run(task, "verify-fact", () -> outbox.load(task));
        if (!stored.fact().equals(fact)) throw new IllegalArgumentException("消息与主库创建事实不符 " + key);
        boolean confirmed = bloom.confirmCreated(task.aggregateId());
        if (!confirmed) log.warn("PROPERTY_BLOOM_CONFIRM_DEFERRED key={}", key);
        return confirmed;
    }

    @PreDestroy public void close() { worker.shutdownNow(); }
}
