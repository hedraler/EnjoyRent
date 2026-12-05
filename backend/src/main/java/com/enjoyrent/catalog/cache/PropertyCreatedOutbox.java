package com.enjoyrent.catalog.cache;

import com.enjoyrent.infrastructure.messaging.MessageTask;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.cache.property-events.enabled", havingValue = "true")
public class PropertyCreatedOutbox {
    static final String TYPE = "PropertyCreated";
    private final JdbcTemplate jdbc;

    public record Task(long aggregateId) implements MessageTask {
        public Task {
            if (aggregateId <= 0) throw new IllegalArgumentException("房源 ID 必须为正数");
        }
        @Override public String kind() { return TYPE; }
        @Override public String key() { return "PROPERTY_CREATED_" + aggregateId; }
    }

    public record Fact(String eventId, String eventType, int schemaVersion, long propertyId,
                       @JsonFormat(shape = JsonFormat.Shape.STRING) Instant occurredAt) {}
    record Delivery(Fact fact, boolean sent) {}
    record Pending(long sequence, Task task) {}

    /** Synchronous listener: an insert failure rolls back the same property creation transaction. */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(PropertyIdBloom.Created event) {
        Task task = new Task(event.id());
        int inserted = jdbc.update("""
                INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,
                                                aggregate_id,aggregate_version,payload_json)
                SELECT ?,?,1,'PROPERTY',id,version,JSON_OBJECT('propertyId',id)
                FROM rental_property WHERE id=?
                """, task.key(), TYPE, event.id());
        if (inserted != 1) throw new IllegalStateException("房源创建事件缺少主库记录");
    }

    /** The primary DB must still contain the creating fact and its property even on a broker redelivery. */
    Delivery load(Task task) {
        return jdbc.queryForObject("""
                SELECT e.event_id,e.occurred_at,e.status FROM domain_event_outbox e
                JOIN rental_property p ON p.id=e.aggregate_id
                WHERE e.event_id=? AND e.event_type=? AND e.aggregate_type='PROPERTY' AND e.schema_version=1
                  AND p.id=? AND JSON_EXTRACT(e.payload_json,'$.propertyId')=p.id
                """, (rs, row) -> new Delivery(new Fact(rs.getString("event_id"), TYPE, 1, task.aggregateId(),
                        rs.getTimestamp("occurred_at").toInstant()), "SENT".equals(rs.getString("status"))),
                task.key(), TYPE, task.aggregateId());
    }

    void markSent(Task task) {
        int changed = jdbc.update("UPDATE domain_event_outbox SET status='SENT',sent_at=CURRENT_TIMESTAMP(3) WHERE event_id=? AND status='PENDING'", task.key());
        if (changed == 0 && !load(task).sent())
            throw new IllegalStateException("无法确认房源创建事件已发送 " + task.key());
    }

    long highWatermark() {
        return jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM domain_event_outbox WHERE event_type=?", Long.class, TYPE);
    }

    List<Pending> pending(long cursor, long high) {
        return jdbc.query("""
                SELECT id,aggregate_id FROM domain_event_outbox WHERE event_type=? AND status='PENDING'
                AND id>? AND id<=? ORDER BY id LIMIT 128
                """, (rs, row) -> new Pending(rs.getLong("id"), new Task(rs.getLong("aggregate_id"))), TYPE, cursor, high);
    }
}
