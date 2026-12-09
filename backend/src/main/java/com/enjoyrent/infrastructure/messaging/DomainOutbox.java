package com.enjoyrent.infrastructure.messaging;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Messages carry a stable reference. Each independent subscriber reads the committed source fact. */
@Component
@RequiredArgsConstructor
@ConditionalOnExpression("${app.phase3.enabled:false} or ${app.phase4.enabled:false}")
public class DomainOutbox {
    public enum Channel {
        SOCIAL("enjoy-rent-social-events"), POST("enjoy-rent-post-events"), WORKFLOW("enjoy-rent-workflow-due"),
        CONVERSATION("enjoy-rent-conversation-events"), WORKSPACE("enjoy-rent-workspace-events");
        final String defaultTopic;
        Channel(String defaultTopic) { this.defaultTopic = defaultTopic; }
    }
    public record Fact(String key, String type, String aggregateType, long id, Long version,
                       JsonNode payload, Channel channel, Instant deliverAt) {}
    public record Recorded(String key, Channel channel, long id) {}
    public record Reference(String key, String type, int schemaVersion) {}
    record Pending(long sequence, Fact fact, boolean sent) {}
    record Pointer(long id, String key) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ApplicationEventPublisher events;
    private final Environment env;

    public String topic(Channel channel) {
        String prefix = channel == Channel.CONVERSATION || channel == Channel.WORKSPACE ? "app.phase4.topic." : "app.phase3.topic.";
        return env.getProperty(prefix + channel.name().toLowerCase(java.util.Locale.ROOT), channel.defaultTopic);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void record(String key, String type, String aggregateType, long id, Long version,
                       Object payload, Channel channel, Instant deliverAt) {
        if (channel == Channel.WORKFLOW && deliverAt == null) throw new IllegalArgumentException("到期任务需要截止时间");
        Instant due = deliverAt == null ? null : Instant.ofEpochMilli(deliverAt.toEpochMilli());
        String body = json.writeValueAsString(payload);
        var fact = new Fact(key, type, aggregateType, id, version, json.readTree(body), channel, due);
        jdbc.update("""
                INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,aggregate_id,
                       aggregate_version,payload_json,delivery_channel,deliver_at) VALUES(?,?,1,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE event_id=event_id
                """, key, type, aggregateType, id, version, body, channel.name(),
                due == null ? null : Timestamp.from(due));
        if (!load(key, true).fact().equals(fact)) {
            throw new IllegalStateException("事件键已被其他业务事实使用 " + key);
        }
        events.publishEvent(new Recorded(key, channel, id));
    }

    Pending load(String key, boolean lock) {
        return jdbc.queryForObject("""
                SELECT * FROM domain_event_outbox WHERE event_id=? AND schema_version=1 AND delivery_channel IS NOT NULL
                """ + (lock ? " FOR SHARE" : ""), (rs, n) -> {
            Timestamp due = rs.getTimestamp("deliver_at");
            var fact = new Fact(rs.getString("event_id"), rs.getString("event_type"), rs.getString("aggregate_type"),
                    rs.getLong("aggregate_id"), rs.getObject("aggregate_version", Long.class),
                    json.readTree(rs.getString("payload_json")), Channel.valueOf(rs.getString("delivery_channel")),
                    due == null ? null : due.toInstant());
            return new Pending(rs.getLong("id"), fact, "SENT".equals(rs.getString("status")));
        }, key);
    }

    long highWatermark() {
        return jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM domain_event_outbox",Long.class);
    }

    List<Pointer> pending(long after, long high, Instant horizon) {
        return jdbc.query("""
                SELECT id,event_id FROM domain_event_outbox WHERE status='PENDING' AND schema_version=1
                AND ((? AND delivery_channel IN ('SOCIAL','POST','WORKFLOW')) OR
                     (? AND delivery_channel IN ('CONVERSATION','WORKSPACE'))) AND (deliver_at IS NULL OR deliver_at<=?)
                AND id>? AND id<=? ORDER BY id LIMIT 64
                """,(rs,n) -> new Pointer(rs.getLong("id"),rs.getString("event_id")),
                env.getProperty("app.phase3.enabled",Boolean.class,false),env.getProperty("app.phase4.enabled",Boolean.class,false),
                Timestamp.from(horizon), after, high);
    }

    void sent(String key) {
        jdbc.update("UPDATE domain_event_outbox SET status='SENT',sent_at=CURRENT_TIMESTAMP(3) WHERE event_id=? AND status='PENDING'", key);
    }

    public RocketSubscription subscription(Channel channel, String tags, String group, String receipt,
                                           Predicate<Fact> handler) {
        Set<String> accepted = Set.copyOf(Arrays.stream(tags.split("\\|\\|")).map(String::trim).toList());
        return new RocketSubscription(topic(channel), tags, group, receipt, (key, body) -> {
            var reference = json.readValue(body, Reference.class);
            if (reference.schemaVersion()!=1 || !reference.key().equals(key) || !accepted.contains(reference.type())) {
                throw new IllegalArgumentException("无效事件引用");
            }
            var fact = load(key, false).fact();
            if (fact.channel()!=channel || !fact.type().equals(reference.type())) throw new IllegalArgumentException("事件类型不匹配");
            return handler.test(fact);
        });
    }
}
