package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.infrastructure.worker.WorkerOnly;

import com.enjoyrent.infrastructure.messaging.DomainOutbox.*;
import com.enjoyrent.transport.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Configuration(proxyBeanMethods=false)
@RequiredArgsConstructor
@WorkerOnly
public class FactRelay {
    private final com.enjoyrent.infrastructure.worker.WorkerLease lease;
    private final ObjectProvider<RocketMqClients> clients;
    private final ObjectProvider<FactHandler> handlers;
    private final ServiceDirectory services;
    private final Trust trust;
    private final JdbcTemplate db;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Value("${ms.relay.keyed:false}")
    private boolean keyed;
    private KeyedRelay relay;
    private String topic(){return "erms-"+services.env()+"-facts";}

    @jakarta.annotation.PostConstruct
    void configure() {
        if(!keyed)return;
        if(!dialect.postgres())throw new IllegalStateException("Keyed delivery requires PostgreSQL");
        relay=new KeyedRelay(services.self(),topic(),lease,db,tx,json,trust,this::receive);
    }

    @jakarta.annotation.PreDestroy
    void release() { if(relay!=null)relay.close(); }

    @Bean
    RocketSubscription facts() {
        if(keyed)return new RocketSubscription(topic(),"*","erms-"+services.env()+"-"+services.self()+"-v2",
                "FACT_ACCEPTED",relay::accept,true);
        return new RocketSubscription(topic(),"*","erms-"+services.env()+"-"+services.self()+"-v2","FACT_COMMITTED",
                (key,body)->receive(key,json.readValue(body,Signed.class)));
    }

    public boolean receive(String key,Signed signed) {
        lease.require();
        Fact fact=json.readValue(signed.event(),Fact.class);
        trust.authenticateFact(fact.source(),signed.event(),signed.proof());
        if(!fact.key().equals(key) || fact.schemaVersion()!=2 || fact.occurredAt()==null || fact.version()==null)
            throw new IllegalArgumentException("事件契约不匹配");
        List<FactHandler> matched=handlers.orderedStream().filter(h->h.accepts(fact.source(),fact.type())).toList();
        if(matched.isEmpty())return true;
        try(var ignored=MDC.putCloseable("requestId",fact.requestId())) {
            if(db.queryForObject("SELECT COUNT(*) FROM event_receipt WHERE source=? AND event_id=?",
                    Long.class,fact.source(),fact.key())>0)return true;
            List<Runnable> writes=matched.stream().map(h->h.prepare(fact)).toList();
            lease.require();
            tx.executeWithoutResult(status->{
                String insert="INSERT INTO event_receipt(source,event_id,event_type,event_time) VALUES(?,?,?,?)";
                try {
                    int changed=db.update(insert+(dialect.postgres()?" ON CONFLICT(source,event_id) DO NOTHING":""),
                            fact.source(),fact.key(),fact.type(),Timestamp.from(fact.occurredAt()));
                    if(changed==0)return;
                } catch(DuplicateKeyException replay){
                    if(dialect.postgres())throw replay;
                    return;
                }
                writes.forEach(Runnable::run);
            });
        }
        return true;
    }

    /** 延时事件到期后才进入普通主题。先确认 Broker 再改状态，进程故障可重投。 */
    @Scheduled(initialDelay=2000,fixedDelayString="${ms.relay.interval:450}")
    public void flush() {
        var mq=clients.getIfAvailable();
        if(mq==null || !mq.isReady()) return;
        if(keyed) {relay.flush(mq);return;}
        List<Fact> batch=db.query("""
            SELECT o.*,t.request_id FROM domain_event_outbox o JOIN fact_trace t ON t.event_id=o.event_id
            WHERE o.schema_version=2 AND o.status='PENDING' AND (o.deliver_at IS NULL OR o.deliver_at<=CURRENT_TIMESTAMP(3))
            ORDER BY o.id LIMIT 64
            """,(rs,i)->new Fact(services.self(),rs.getString("event_id"),rs.getString("event_type"),2,
                    rs.getString("aggregate_type"),rs.getLong("aggregate_id"),
                    Objects.requireNonNullElse(rs.getObject("aggregate_version",Long.class),rs.getLong("id")),
                    rs.getTimestamp("occurred_at").toInstant(),json.readTree(rs.getString("payload_json")),
                    Channel.valueOf(rs.getString("delivery_channel")),instant(rs.getTimestamp("deliver_at")),
                    rs.getString("request_id")));
        for(var fact:batch) {
            try {
                lease.require();
                byte[] bytes=json.writeValueAsBytes(fact);
                String message=mq.sendJson(topic(),fact.type(),fact.key(),new Signed(bytes,trust.seal(bytes)));
                db.update("""
                    UPDATE domain_event_outbox SET status='SENT',sent_at=CURRENT_TIMESTAMP(3)
                    WHERE event_id=? AND status='PENDING'
                    """,fact.key());
                log.info("request={} published={} message={}",fact.requestId(),fact.key(),message);
            } catch(Exception failure) {
                log.warn("publish_pending event={} cause={}",fact.key(),failure.getClass().getSimpleName());
                break;
            }
        }
    }
    private Instant instant(Timestamp value){return value==null?null:value.toInstant();}
}
