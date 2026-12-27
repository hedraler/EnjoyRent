package com.enjoyrent.owner.workspace;

import com.enjoyrent.transport.Delegation;
import com.enjoyrent.transport.Trust;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceReadsTest {
    private void enter(long id){
        String trace=UUID.randomUUID().toString();
        Delegation.start(new Trust.Verified("gateway",new Trust.Identity(id,UUID.randomUUID().toString(),
                "fixture",List.of("OWNER"),Instant.now().plusSeconds(30)),trace,"nonce","local"));
        MDC.put("testTrace","key-"+id);
    }
    @AfterEach void finish(){Delegation.finish();MDC.clear();}
    @Test void barrierForcesOverlapAndKeepsActorOnReusedThreads() throws Exception {
        try(var reads=new WorkspaceReads(true,1,1,Duration.ofSeconds(2))){
            for(long id:List.of(31L,72L,31L)){
                enter(id);
                var allStarted=new CountDownLatch(3);
                var gate=new CountDownLatch(1);
                var workerIds=ConcurrentHashMap.newKeySet();
                String trace=Delegation.trace();
                try(var batch=reads.start()){
                    java.util.function.Function<String,String> work=name->{
                        workerIds.add(Thread.currentThread().threadId());
                        assertEquals(id,Delegation.actor().id());
                        assertEquals(trace,Delegation.trace());
                        assertEquals("key-"+id,MDC.get("testTrace"));
                        assertNull(MDC.get("other"));
                        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                        MDC.put("other","must-not-leak");
                        allStarted.countDown();
                        try{assertTrue(gate.await(1,TimeUnit.SECONDS));}
                        catch(InterruptedException e){throw new AssertionError(e);}
                        return name;
                    };
                    var a=batch.submit("promotion",()->work.apply("first"));
                    var b=batch.submit("property",()->work.apply("second"));
                    var c=batch.submit("wallet",()->work.apply("third"));
                    assertTrue(allStarted.await(1,TimeUnit.SECONDS));
                    assertEquals(3,workerIds.size());
                    gate.countDown();
                    batch.await();
                    assertEquals(List.of("first","second","third"),List.of(a.get(),b.get(),c.get()));
                    assertNull(MDC.get("other"));
                }
            }
        }
    }
    @Test void rejectionIsVisibleAndQueuedTaskIsRemoved() throws Exception {
        enter(23);
        try(var reads=new WorkspaceReads(true,1,1,Duration.ofSeconds(2));var a=reads.start()){
            var started=new CountDownLatch(1);
            var gate=new CountDownLatch(1);
            a.submit("wallet",()->{
                started.countDown();
                try{gate.await();}catch(InterruptedException e){throw new AssertionError(e);}
                return 42;
            });
            assertTrue(started.await(1,TimeUnit.SECONDS));
            try(var b=reads.start();var c=reads.start()){
                b.submit("wallet",()->fail("Cancelled call ran"));
                var error=assertThrows(ResponseStatusException.class,()->c.submit("wallet",()->3));
                assertEquals(503,error.getStatusCode().value());
            }
            gate.countDown();
            a.await();
            try(var b=reads.start()){
                var r=b.submit("wallet",()->7);
                b.await();
                assertEquals(7,r.get());
            }
        }
    }
    @Test void timeoutInterruptsTheWorkerAndDoesNotRestartTheClock() throws Exception {
        enter(23);
        var interrupted=new CountDownLatch(1);
        try(var reads=new WorkspaceReads(true,1,1,Duration.ofMillis(200))){
            long start=System.nanoTime();
            try(var batch=reads.start()){
                var entered=new CountDownLatch(1);
                batch.submit("wallet",()->{
                    entered.countDown();
                    try{Thread.sleep(8000);}catch(InterruptedException e){interrupted.countDown();}
                    return 1;
                });
                assertTrue(entered.await(1,TimeUnit.SECONDS));
                Thread.sleep(125);
                var error=assertThrows(ResponseStatusException.class,batch::await);
                assertEquals(504,error.getStatusCode().value());
                assertTrue(Duration.ofNanos(System.nanoTime()-start).toMillis()<310);
            }
            assertTrue(interrupted.await(1,TimeUnit.SECONDS));
        }
    }
    @Test void laterFailureDoesNotWaitForSlowFirstRead(){
        enter(5);
        try(var reads=new WorkspaceReads(true,1,2,Duration.ofSeconds(2));var batch=reads.start()){
            batch.submit("promotion",()->{
                try{Thread.sleep(5000);}catch(InterruptedException cancelled){Thread.currentThread().interrupt();}
                return 1;
            });
            batch.submit("property",()->2);
            batch.submit("wallet",()->{throw new IllegalStateException("No balance available");});
            var e=assertThrows(ResponseStatusException.class,batch::await);
            assertEquals(503,e.getStatusCode().value());
            assertInstanceOf(IllegalStateException.class,e.getCause());
        }
    }
    @Test void switchedOffRetainsSerialOrder() {
        try(var reads=new WorkspaceReads(false);var batch=reads.start()){
            var ordinal=new AtomicInteger();
            var first=batch.submit("promotion",ordinal::incrementAndGet);
            var second=batch.submit("wallet",ordinal::incrementAndGet);
            batch.await();
            assertEquals(0,ordinal.get());
            assertEquals(1,first.get());
            assertEquals(2,second.get());
        }
    }
}
