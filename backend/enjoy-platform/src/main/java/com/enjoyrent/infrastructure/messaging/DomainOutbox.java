package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.transport.Delegation;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.*;

/** 事件号标识业务动作，版本只用于本对象状态的比较，二者不能相互替代。 */
@Component
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class DomainOutbox {
    public enum Channel {SOCIAL, POST, WORKFLOW, CONVERSATION, WORKSPACE, FACT}
    public record Fact(String source,String key,String type,int schemaVersion,String aggregateType,long id,
                       Long version,Instant occurredAt,JsonNode payload,Channel channel,Instant deliverAt,String requestId) {}
    public record Signed(byte[] event,String proof) {}
    public record Recorded(Channel channel,long id){}
    private final org.springframework.context.ApplicationEventPublisher events;
    private final JdbcTemplate jdbc;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Value("${ms.relay.keyed:false}")
    private boolean keyed;

    public long next(String kind,Object key) {
        if(dialect.postgres())return Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO fact_version(object_kind,object_key,revision) VALUES(?,?,1)
                ON CONFLICT(object_kind,object_key) DO UPDATE SET revision=fact_version.revision+1
                RETURNING revision
                """,Long.class,kind,key.toString()));
        jdbc.update("""
                INSERT INTO fact_version(object_kind,object_key,revision) VALUES(?,?,1)
                ON DUPLICATE KEY UPDATE revision=revision+1
                """,kind,key.toString());
        return jdbc.queryForObject("SELECT revision FROM fact_version WHERE object_kind=? AND object_key=?",
                Long.class,kind,key.toString());
    }

    public void change(String type,String aggregate,long id,long version,Object payload) {
        record(type+"_"+id+"_"+version,type,aggregate,id,version,payload,Channel.FACT,null);
    }

    public void record(String key,String type,String aggregate,long id,Long version,
                       Object payload,Channel channel,Instant deliverAt) {
        if (key.length()>96 || type.length()>64 || channel==Channel.WORKFLOW && deliverAt==null)
            throw new IllegalArgumentException("无效事件参数");
        String body=json.writeValueAsString(payload);
        // Serialize allocations as well as publication. Without the transaction lock
        // a later id can become visible before an earlier concurrent INSERT commits.
        if(keyed && dialect.postgres() && deliverAt==null) {
            jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                (rs,i)->Boolean.TRUE,"outbox:"+aggregate+":"+id);
        }
        jdbc.update(dialect.sql("""
                INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,aggregate_id,
                aggregate_version,payload_json,delivery_channel,deliver_at) VALUES(?,?,2,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE event_id=event_id
                ""","""
                INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,aggregate_id,
                aggregate_version,payload_json,delivery_channel,deliver_at) VALUES(?,?,2,?,?,?,CAST(? AS jsonb),?,?)
                ON CONFLICT(event_id) DO NOTHING
                """),key,type,aggregate,id,version,body,channel.name(),
                deliverAt==null?null:Timestamp.from(Instant.ofEpochMilli(deliverAt.toEpochMilli())));
        Integer match=jdbc.queryForObject(dialect.sql("""
                SELECT COUNT(*) FROM domain_event_outbox WHERE event_id=? AND event_type=? AND schema_version=2
                AND aggregate_type=? AND aggregate_id=? AND aggregate_version <=> ? AND payload_json=CAST(? AS JSON)
                AND delivery_channel=? AND deliver_at <=> ?
                ""","""
                SELECT COUNT(*) FROM domain_event_outbox WHERE event_id=? AND event_type=? AND schema_version=2
                AND aggregate_type=? AND aggregate_id=? AND aggregate_version IS NOT DISTINCT FROM ?
                AND payload_json=CAST(? AS jsonb) AND delivery_channel=? AND deliver_at IS NOT DISTINCT FROM ?
                """),Integer.class,key,type,aggregate,id,version,body,channel.name(),
                deliverAt==null?null:Timestamp.from(Instant.ofEpochMilli(deliverAt.toEpochMilli())));
        if(!Integer.valueOf(1).equals(match))throw new IllegalStateException("业务事件号冲突");
        jdbc.update(dialect.sql("INSERT INTO fact_trace VALUES(?,?) ON DUPLICATE KEY UPDATE event_id=event_id",
                "INSERT INTO fact_trace VALUES(?,?) ON CONFLICT(event_id) DO NOTHING"),key,Delegation.trace());
        events.publishEvent(new Recorded(channel,id));
    }
}
