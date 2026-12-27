package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.infrastructure.messaging.DomainOutbox.*;
import com.enjoyrent.infrastructure.worker.WorkerLease;
import com.enjoyrent.transport.Trust;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiPredicate;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** A writer lease covers one source DB. The durable unit of work is still an outbox
 * row. Never reserve or acknowledge a successor until its head has committed. */
@Slf4j
final class KeyedRelay implements AutoCloseable {
    private final String source;
    private final String topic;
    private final WorkerLease lease;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Trust trust;
    private final BiPredicate<String,Signed> handle;
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(4,4,30,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(28),Thread.ofPlatform().name("fact-dispatch-",0).daemon().factory(),
            new ThreadPoolExecutor.AbortPolicy());
    private long nextAudit;
    private volatile boolean stopped;

    KeyedRelay(String source,String topic,WorkerLease lease,JdbcTemplate db,TransactionTemplate tx,
               ObjectMapper json,Trust trust,BiPredicate<String,Signed> handle) {
        this.source=source;
        this.topic=topic;
        this.lease=lease;
        this.db=db;
        this.tx=tx;
        this.json=json;
        this.trust=trust;
        this.handle=handle;
        pool.allowCoreThreadTimeOut(true);
        if(!Integer.valueOf(1).equals(db.queryForObject(
                "SELECT version FROM relay_v1.installation WHERE singleton",Integer.class)))
            throw new IllegalStateException("Missing relay migration");
    }

    // A timer is an independent command. Its due time must not fence current state transitions.
    record Key(String source,String kind,long id,String timer) {
        String stream() { return source+"/"+kind.length()+":"+kind+"/"+id+"/"+timer; }
        static Key from(Fact f) {
            return new Key(f.source(),f.aggregateType(),f.id(),f.deliverAt()==null?"":f.key());
        }
    }
    private record Retry(long ordinal,String event,byte[] body,String source) {}

    private void dispatch(String lane,Runnable work) {
        if(stopped || !active.add(lane))return;
        try {
            pool.execute(()->{
                try { if(!stopped)work.run(); }
                catch(RuntimeException ex) {log.warn("relay_lane_failure cause={}",ex.getClass().getSimpleName());}
                finally {active.remove(lane); MDC.clear();}
            });
        } catch(RejectedExecutionException full) {
            active.remove(lane);
            log.warn("relay_saturated queue={}",pool.getQueue().size());
        }
    }

    void flush(RocketMqClients mq) {
        lease.require();
        // Rank before applying backoff: an unavailable head must still fence its successors.
        var retry=db.query("""
            WITH firsts AS (SELECT stream,min(ordinal) ordinal FROM relay_v1.deferred
                WHERE stage='APPLY' GROUP BY stream)
            SELECT f.stream FROM firsts f JOIN relay_v1.deferred d USING(ordinal)
            WHERE NOT d.parked AND d.retry_after<=statement_timestamp() ORDER BY f.ordinal LIMIT 8
            """,(rs,i)->rs.getString(1));
        for(var stream:retry)dispatch("apply:"+stream,()->resume(stream));
        var heads=db.query("""
            WITH heads AS (SELECT aggregate_type,aggregate_id,
                CASE WHEN deliver_at IS NULL THEN '' ELSE event_id END timer,min(id) head
                FROM domain_event_outbox WHERE status='PENDING' AND schema_version=2
                    AND (deliver_at IS NULL OR deliver_at<=statement_timestamp())
                GROUP BY 1,2,3)
            SELECT h.aggregate_type,h.aggregate_id,h.timer FROM heads h
            JOIN domain_event_outbox o ON o.id=h.head
            LEFT JOIN relay_v1.deferred d ON d.stage='SEND' AND d.source=? AND d.event_id=o.event_id
            WHERE d.ordinal IS NULL OR (NOT d.parked AND d.retry_after<=statement_timestamp())
            ORDER BY h.head LIMIT 24
            """,(rs,i)->new Key(source,rs.getString(1),rs.getLong(2),rs.getString(3)),source);
        for(var head:heads)dispatch("send:"+head.stream(),()->send(head,mq));
        if(System.nanoTime()-nextAudit>=0) {
            nextAudit=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);
            var status=db.queryForMap("""
                SELECT count(*) pending, extract(epoch FROM statement_timestamp()-min(occurred_at)) age,
                 (SELECT count(*) FROM relay_v1.deferred WHERE parked) parked
                FROM domain_event_outbox WHERE status='PENDING' AND schema_version=2
                AND (deliver_at IS NULL OR deliver_at<=statement_timestamp())
                """);
            var age=(Number)status.get("age");
            if((age!=null && age.longValue()>=30)||((Number)status.get("parked")).longValue()>0)
                log.warn("relay_backlog pending={} age_seconds={} parked={} running={} queued={}",status.get("pending"),
                    age,status.get("parked"),pool.getActiveCount(),pool.getQueue().size());
        }
    }

    private void send(Key key,RocketMqClients mq) {
        // The scheduling query can race a prior sender parking this very head.
        // Keep a blocked row in order as a barrier, never filter it out to expose its successor.
        var rows=db.query("""
            SELECT o.*,t.request_id,(d.parked OR d.retry_after>statement_timestamp()) blocked
            FROM domain_event_outbox o LEFT JOIN fact_trace t ON t.event_id=o.event_id
            LEFT JOIN relay_v1.deferred d ON d.stage='SEND' AND d.source=? AND d.event_id=o.event_id
            WHERE o.status='PENDING' AND o.schema_version=2 AND o.aggregate_type=? AND o.aggregate_id=?
            AND (CASE WHEN o.deliver_at IS NULL THEN '' ELSE o.event_id END)=?
            AND (o.deliver_at IS NULL OR o.deliver_at<=statement_timestamp()) ORDER BY o.id LIMIT 64
            """,(rs,i)->rs.getBoolean("blocked")?null:new Entry(rs.getString("event_id"),rs.getString("event_type"),
                    Objects.requireNonNullElse(rs.getObject("aggregate_version",Long.class),rs.getLong("id")),
                    rs.getTimestamp("occurred_at").toInstant(),rs.getString("payload_json"),
                    rs.getString("delivery_channel"),rs.getObject("deliver_at")==null?null:rs.getTimestamp("deliver_at").toInstant(),
                    rs.getString("request_id")),source,key.kind(),key.id(),key.timer());
        for(var row:rows) {
            if(row==null || stopped || Thread.currentThread().isInterrupted())return;
            lease.require();
            try(var ignored=MDC.putCloseable("requestId",Objects.requireNonNull(row.trace()))) {
                var fact=new Fact(source,row.event(),row.type(),2,key.kind(),key.id(),row.version(),
                        row.at(),json.readTree(row.payload()),Channel.valueOf(row.channel()),row.due(),row.trace());
                byte[] bytes=json.writeValueAsBytes(fact);
                String message=mq.sendOrdered(topic,row.type(),row.event(),new Signed(bytes,trust.seal(bytes)),key.stream());
                lease.require();
                // One atomic statement saves the transaction start, DELETE and commit round trips.
                int changed=db.queryForObject("""
                    WITH done AS (UPDATE domain_event_outbox SET status='SENT',sent_at=clock_timestamp()
                        WHERE event_id=? AND status='PENDING' RETURNING event_id),
                    cleared AS (DELETE FROM relay_v1.deferred d USING done
                        WHERE d.stage='SEND' AND d.source=? AND d.event_id=done.event_id)
                    SELECT count(*) FROM done
                    """,Integer.class,row.event(),source);
                if(changed!=1)throw new IllegalStateException("Unexpected outbox state");
                log.info("request={} published={} message={}",row.trace(),row.event(),message);
            } catch(Exception failure) {
                lease.require();
                tx.executeWithoutResult(status->{
                    db.update("""
                        INSERT INTO relay_v1.deferred(stage,source,stream,event_id,reason)
                        VALUES('SEND',?,?,?,'send') ON CONFLICT DO NOTHING
                        """,source,key.stream(),row.event());
                    backoff("SEND",source,row.event(),failure);
                });
                return;
            }
        }
    }

    private record Entry(String event,String type,long version,Instant at,String payload,String channel,Instant due,String trace) {}

    private void backoff(String stage,String origin,String event,Exception cause) {
        String reason=cause.getClass().getSimpleName();
        Integer attempts=db.queryForObject("""
            UPDATE relay_v1.deferred SET attempts=attempts+1,parked=(attempts+1>=8),reason=?,
                retry_after=clock_timestamp()+interval '200 milliseconds'*(1<<least(attempts,5))
            WHERE stage=? AND source=? AND event_id=? RETURNING attempts
            """,Integer.class,reason.substring(0,Math.min(reason.length(),96)),stage,origin,event);
        log.warn("relay_retry stage={} attempts={} parked={} cause={}",stage,attempts,attempts>=8,reason);
    }

    // Consumer callback is ordered by the broker partition. After the first business
    // error accept the verified envelope durably and serialize this stream in PG.
    // Failure of that write propagates to the listener, leaving the queue suspended.
    boolean accept(String event,byte[] bytes) {
        lease.require();
        Fact f;
        Signed signed;
        try {
            signed=json.readValue(bytes,Signed.class);
            f=json.readValue(signed.event(),Fact.class);
            trust.authenticateFact(f.source(),signed.event(),signed.proof());
            if(!Objects.equals(f.key(),event) || event==null || event.length()>96 || f.schemaVersion()!=2
                    || f.version()==null || f.occurredAt()==null || f.aggregateType()==null
                    || f.aggregateType().length()>40 || f.requestId()==null)
                throw new IllegalArgumentException("Invalid fact contract");
        } catch(RuntimeException invalid) {
            // Do not retain unauthenticated content. Only the digest can enter quarantine.
            db.update("""
                INSERT INTO relay_v1.deferred(stage,source,stream,event_id,reason,parked)
                VALUES('INVALID','unknown','-',?,'untrusted',true) ON CONFLICT DO NOTHING
                """,digest(bytes));
            log.warn("relay_untrusted quarantined=true");
            return true;
        }
        String stream=Key.from(f).stream();
        boolean waiting=Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT FROM relay_v1.deferred WHERE stage='APPLY' AND stream=?)",Boolean.class,stream));
        RuntimeException error=null;
        if(!waiting) {
            try { if(handle.test(event,signed))return true; }
            catch(RuntimeException failed) { error=failed; }
        }
        lease.require();
        final RuntimeException cause=error;
        tx.executeWithoutResult(status->{
            int n=db.update("""
                INSERT INTO relay_v1.deferred(stage,source,stream,event_id,envelope,reason)
                VALUES('APPLY',?,?,?,?,'waiting') ON CONFLICT DO NOTHING
                """,f.source(),stream,event,bytes);
            if(n>0 && cause!=null)backoff("APPLY",f.source(),event,cause);
        });
        log.info("request={} relay_deferred stage=APPLY",f.requestId());
        return true;
    }

    private static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }

    private void resume(String stream) {
        var pending=db.query("""
            SELECT ordinal,event_id,envelope,parked OR retry_after>statement_timestamp() blocked,source
            FROM relay_v1.deferred WHERE stage='APPLY' AND stream=? ORDER BY ordinal LIMIT 64
            """,(rs,i)->rs.getBoolean(4)?null:new Retry(rs.getLong(1),rs.getString(2),rs.getBytes(3),rs.getString(5)),stream);
        for(var p:pending) {
            if(p==null || stopped || Thread.currentThread().isInterrupted())return;
            lease.require();
            try {
                var signed=json.readValue(p.body(),Signed.class);
                var fact=json.readValue(signed.event(),Fact.class);
                if(!p.source().equals(fact.source())||!Key.from(fact).stream().equals(stream)||!handle.test(p.event(),signed))
                    throw new IllegalStateException("Invalid pending receipt");
                lease.require();
                db.update("DELETE FROM relay_v1.deferred WHERE stage='APPLY' AND ordinal=?",p.ordinal());
                log.info("request={} relay_applied stage=APPLY",fact.requestId());
            } catch(RuntimeException failure) {
                lease.require();
                // Even a corrupt stored envelope must back off and eventually park.
                backoff("APPLY",p.source(),p.event(),failure);
                return;
            }
        }
    }

    @Override public void close() {
        stopped=true;
        pool.shutdown();
        try { if(!pool.awaitTermination(5,TimeUnit.SECONDS))pool.shutdownNow(); }
        catch(InterruptedException interrupted) {pool.shutdownNow();Thread.currentThread().interrupt();}
    }
}
