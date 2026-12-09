package com.enjoyrent.infrastructure.messaging;

import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

@Component
@Slf4j
@RequiredArgsConstructor
@ConditionalOnExpression("${app.phase3.enabled:false} or ${app.phase4.enabled:false}")
public class DomainDelivery {
    private final DomainOutbox outbox;
    private final RocketMqClients clients;
    private final ObjectMapper json;
    // Configure below the verified timerMaxDelaySec for the deployed Broker.
    @Value("${app.phase3.send-window-seconds:86400}") private long windowSeconds;
    private final ExecutorService worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(512), Thread.ofPlatform().daemon().name("domain-outbox-", 1).factory());
    private long cursor, high;
    private final AtomicBoolean recovering = new AtomicBoolean();

    @TransactionalEventListener
    public void committed(DomainOutbox.Recorded event) {
        if (!clients.isReady()) return;
        try { worker.execute(() -> send(event.key())); }
        catch (RejectedExecutionException full) { log.debug("Outbox recovery will send {}", event.key()); }
    }

    @EventListener(RocketMqClients.Ready.class)
    @Scheduled(fixedDelayString="${app.phase3.recovery-ms:5000}")
    public void recover() {
        if (!clients.isReady() || !recovering.compareAndSet(false,true)) return;
        try {
            worker.execute(() -> {
                try {
                    if (cursor==0) high=outbox.highWatermark();
                    var page = outbox.pending(cursor, high, Instant.now().plusSeconds(windowSeconds));
                    for (var item : page) {
                        send(item.key());
                        cursor=item.id();
                    }
                    if (page.size() < 64 || cursor>=high) cursor=0;
                } catch (RuntimeException failure) {
                    log.warn("DOMAIN_RECOVERY_DEFERRED",failure);
                } finally { recovering.set(false); }
            });
        } catch (RejectedExecutionException busy) { recovering.set(false); }
    }

    private void send(String key) {
        try {
            var row = outbox.load(key, false);
            var fact = row.fact();
            if (row.sent() || (fact.deliverAt()!=null && fact.deliverAt().isAfter(Instant.now().plusSeconds(windowSeconds)))) return;
            var reference = new DomainOutbox.Reference(key, fact.type(), 1);
            String topic = outbox.topic(fact.channel());
            if (fact.deliverAt()==null) clients.sendJson(topic, fact.type(), key, reference);
            else clients.sendAt(topic, fact.type(), key, json.writeValueAsBytes(reference), fact.deliverAt());
            outbox.sent(key);
        } catch (Exception failure) {
            log.warn("DOMAIN_SEND_PENDING key={}", key, failure);
        }
    }

    @PreDestroy public void close() { worker.shutdownNow(); }
}
