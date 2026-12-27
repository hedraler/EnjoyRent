package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.common.business.DatabaseDialect;
import com.enjoyrent.infrastructure.worker.WorkerLease;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** A real transaction barrier, separate from the direct SQL event generator in the relay throughput test. */
@EnabledIfEnvironmentVariable(named="ER_ASSISTANT_EPHEMERAL", matches="[0-9a-f]{40}")
class PostgresOutboxOrderIT {
    @Test void fenceSameKeyBeforeAllocationWhileOthersAndTimersCanCommit() throws Exception {
        assertEquals("exercise",System.getenv("ER_PG_INTEGRATION"));
        assertEquals("25532",System.getenv("MS_PG_PORT"));
        String url="jdbc:postgresql://127.0.0.1:25532/ms_exercise_trade?sslmode=disable&stringtype=unspecified";
        var ds=new DriverManagerDataSource(url,"ms_exercise_trade",System.getenv("ER_PG_TRADE_PASSWORD"));
        var sql=new JdbcTemplate(ds);
        assertEquals(1,sql.queryForObject("SELECT COUNT(*) FROM rentagent_isolated_probe WHERE token=?",
                Integer.class,System.getenv("ER_ASSISTANT_EPHEMERAL")));
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        var outbox=new DomainOutbox(event->{},sql,new DatabaseDialect(url,"exercise","trade"),new ObjectMapper());
        ReflectionTestUtils.setField(outbox,"keyed",true);
        String key="order_"+UUID.randomUUID();
        String kind="M75_ORDER_IT";
        var unlock=new CountDownLatch(1);
        var head=new CompletableFuture<Integer>();
        var follower=new CompletableFuture<Integer>();
        try(var workers=Executors.newFixedThreadPool(2)) {
            var first=workers.submit(()->tx.executeWithoutResult(state->{
                outbox.record(key+"_1","Test",kind,51,1L,Map.of("seq",1),DomainOutbox.Channel.FACT,null);
                head.complete(sql.queryForObject("SELECT pg_backend_pid()",Integer.class));
                try { assertTrue(unlock.await(20,SECONDS)); }
                catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException(ex);}
            }));
            try {
                var parent=head.get(8,SECONDS);
                var second=workers.submit(()->tx.executeWithoutResult(state->{
                    sql.execute("SET LOCAL lock_timeout='15s'");
                    follower.complete(sql.queryForObject("SELECT pg_backend_pid()",Integer.class));
                    outbox.record(key+"_2","Test",kind,51,2L,Map.of("seq",2),DomainOutbox.Channel.FACT,null);
                }));
                var child=follower.get(5,SECONDS);
                long deadline=System.nanoTime()+SECONDS.toNanos(5);
                while(!Boolean.TRUE.equals(sql.queryForObject("SELECT ?=ANY(pg_blocking_pids(?))",Boolean.class,parent,child))){
                    assertFalse(second.isDone(),"later writer escaped the first transaction");
                    assertTrue(System.nanoTime()<deadline,"no PostgreSQL lock evidence");
                    Thread.sleep(15);
                }
                tx.executeWithoutResult(state->{
                    sql.execute("SET LOCAL lock_timeout='2s'");
                    outbox.record(key+"_other","Test",kind,52,1L,Map.of(),DomainOutbox.Channel.FACT,null);
                    outbox.record(key+"_due","Test",kind,51,3L,Map.of(),DomainOutbox.Channel.WORKFLOW,
                            Instant.now().plusSeconds(600));
                });
                assertFalse(second.isDone());
                assertEquals(List.of(key+"_other",key+"_due"),sql.queryForList(
                        "SELECT event_id FROM domain_event_outbox WHERE aggregate_type=? ORDER BY id",String.class,kind));
                unlock.countDown();
                first.get(5,SECONDS);
                second.get(5,SECONDS);
            } finally {unlock.countDown();}
        }
        tx.executeWithoutResult(state->{
            outbox.record(key+"_cancel","Test",kind,51,4L,Map.of(),DomainOutbox.Channel.FACT,null);
            state.setRollbackOnly();
        });
        assertEquals(List.of(key+"_1",key+"_2"),sql.queryForList("""
                SELECT o.event_id FROM domain_event_outbox o JOIN fact_trace t USING(event_id)
                WHERE aggregate_type=? AND aggregate_id=51 AND deliver_at IS NULL ORDER BY o.id
                """,String.class,kind));
        assertEquals(0,sql.queryForObject("SELECT COUNT(*) FROM fact_trace WHERE event_id=?",Integer.class,key+"_cancel"));
        assertEquals(0,sql.queryForObject("SELECT COUNT(*) FROM domain_event_outbox WHERE event_id=?",Integer.class,key+"_cancel"));

        // An old scheduler result must not dispatch a head just put into backoff,
        // nor skip the head and send the next event on this key.
        var lane=new KeyedRelay.Key("trade",kind,51,"");
        var lease=mock(WorkerLease.class);
        var broker=mock(RocketMqClients.class);
        sql.update("""
            INSERT INTO relay_v1.deferred(stage,source,stream,event_id,reason,attempts,retry_after)
            VALUES('SEND','trade',?,?,'fixture',7,clock_timestamp()+interval '1 hour')
            """, lane.stream(),key+"_1");
        try(var relay=new KeyedRelay("trade","test",lease,sql,tx,new ObjectMapper(),null,
                (event,body)->{throw new AssertionError("corrupt envelope was dispatched");})) {
            ReflectionTestUtils.invokeMethod(relay,"send",lane,broker);
            sql.update("UPDATE relay_v1.deferred SET parked=true,retry_after=now(),attempts=8 WHERE event_id=?",key+"_1");
            ReflectionTestUtils.invokeMethod(relay,"send",lane,broker);
            verifyNoInteractions(lease,broker);
            assertEquals(1,sql.queryForObject("SELECT count(*) FROM relay_v1.deferred WHERE stage='SEND' AND stream=?",
                    Integer.class,lane.stream()));
            sql.update("""
                INSERT INTO relay_v1.deferred(stage,source,stream,event_id,envelope,reason,attempts)
                VALUES('APPLY','trade',?,?,?,'fixture',7)
                """,lane.stream(),key+"_bad",new byte[]{1,2});
            ReflectionTestUtils.invokeMethod(relay,"resume",lane.stream());
            assertTrue(sql.queryForObject("""
                SELECT parked AND attempts=8 FROM relay_v1.deferred WHERE stage='APPLY' AND event_id=?
                """,Boolean.class,key+"_bad"));
        }
    }
}
