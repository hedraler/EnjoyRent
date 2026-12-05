package com.enjoyrent.booking.mq;

import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;

import static com.enjoyrent.infrastructure.messaging.DomainOutbox.Channel.WORKFLOW;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="app.phase3.enabled", havingValue="true")
public class WorkflowDeadlineDelivery {
    private final DomainOutbox outbox;
    private final LeaseService leases;
    private final RewardService rewards;

    /** 同步登记，业务事务回滚时任务一并回滚。 */
    @EventListener
    public void register(WorkflowDeadline due) {
        outbox.record(due.key(), due.kind().name(), aggregate(due.kind()), due.id(), null,
                Map.of("expectedAtMillis", due.expectedAt().toEpochMilli()), WORKFLOW, due.expectedAt());
    }

    @Bean
    @ConditionalOnProperty(name="app.phase3.workflow-consumer-enabled", havingValue="true", matchIfMissing=true)
    public RocketSubscription workflowDeadlineSubscription(
            @Value("${app.phase3.workflow-group:enjoy-rent-workflow-due-v3}") String group) {
        return outbox.subscription(WORKFLOW, "INTENT_DUE || REWARD_DUE", group, "WORKFLOW_DUE_CHECKED", this::check);
    }

    boolean check(DomainOutbox.Fact event) {
        var kind = WorkflowDeadline.Kind.valueOf(event.type());
        var expectedAt = Instant.ofEpochMilli(event.payload().required("expectedAtMillis").longValue());
        var due = new WorkflowDeadline(kind, event.id(), expectedAt);
        if (!due.key().equals(event.key()) || !expectedAt.equals(event.deliverAt())
                || !aggregate(kind).equals(event.aggregateType())) {
            throw new IllegalArgumentException("Workflow deadline identity mismatch");
        }
        return switch (kind) {
            case INTENT_DUE -> leases.expire(due.id(), expectedAt);
            case REWARD_DUE -> rewards.settle(due.id(), expectedAt);
        };
    }

    private static String aggregate(WorkflowDeadline.Kind kind) {
        return switch (kind) {
            case INTENT_DUE -> "LEASE_INTENT";
            case REWARD_DUE -> "REWARD_CLAIM";
        };
    }
}
