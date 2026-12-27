package com.enjoyrent.booking.service;

import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.booking.service.AssistantBookingService.Confirmation;
import com.enjoyrent.booking.service.AssistantBookingService.Receipt;
import com.enjoyrent.booking.service.AssistantBookingService.Selection;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.DatabaseDialect;
import com.enjoyrent.common.business.OperationAudit;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.Inventory.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Real trade tables, transaction coordinator, selection checks and tenant receipts.
 * Only the external property RPC and unrelated effects are substituted. The
 * test process owns a disposable exercise database and cannot reach an HTTP service.
 */
@EnabledIfEnvironmentVariable(named="ER_ASSISTANT_EPHEMERAL", matches="[0-9a-f]{40}")
class PostgresAssistantBookingIT {
    private JdbcTemplate sql;
    private TradeReservations coordinator;
    private AssistantBookingService assistant;
    private final Map<String,Order> prepared = new ConcurrentHashMap<>();
    private final TradeDirectory directory = mock(TradeDirectory.class);
    private final FundsJobs funds = mock(FundsJobs.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final BookingOutbox outbox = mock(BookingOutbox.class);
    private final AtomicBoolean lostFinish = new AtomicBoolean();
    private final AtomicBoolean failAudit = new AtomicBoolean();
    private final CountDownLatch inHold = new CountDownLatch(1);
    private CountDownLatch release = new CountDownLatch(0);
    private final Instant future = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS);
    private final UUID id = UUID.randomUUID();

    private static BusinessActor tenant(long user) {
        return new BusinessActor(user, Set.of("ROLE_TENANT"));
    }

    private Confirmation application(long unit) {
        return new Confirmation(new Selection(82,unit,5,318000,future),id,DepositService.AMOUNT_FEN,true);
    }

    private Result phase(String operation, String phase) {
        var o = prepared.get(operation);
        return new Result(operation, phase, o.unit(), o.actor(), o.purpose(), o.version());
    }

    @BeforeEach
    void isolated() {
        assertEquals("exercise",System.getenv("ER_PG_INTEGRATION"));
        int port = Integer.parseInt(System.getenv("MS_PG_PORT"));
        String url = "jdbc:postgresql://127.0.0.1:" + port + "/ms_exercise_trade?sslmode=disable&stringtype=unspecified";
        var ds = new DriverManagerDataSource(url,"ms_exercise_trade",System.getenv("ER_PG_TRADE_PASSWORD"));
        sql = new JdbcTemplate(ds);
        assertEquals("ms_exercise_trade", sql.queryForObject("SELECT current_database()", String.class));
        assertEquals(1, sql.queryForObject("SELECT COUNT(*) FROM rentagent_isolated_probe WHERE token=?",
                Integer.class, System.getenv("ER_ASSISTANT_EPHEMERAL")));
        var db = new BusinessStore(sql, new DatabaseDialect(url,"exercise","trade"));
        var json = new ObjectMapper();
        when(directory.unit(anyLong())).thenAnswer(invocation -> {
            long unit = invocation.getArgument(0);
            String snapshot = json.writeValueAsString(Map.of("input",Map.of("title","合成房源","city","杭州"),
                    "units",List.of(Map.of("id",unit,"monthlyRentFen",318000,"name","合成单元"))));
            return new Listing(82,901,902L,5,2,true,"WHOLE",snapshot,List.of(unit),List.of(),Instant.now());
        });
        when(directory.inventory(eq("hold"),any(Order.class),eq(Result.class))).thenAnswer(call -> {
            Order o = call.getArgument(1);
            assertNull(prepared.putIfAbsent(o.operation(),o));
            inHold.countDown();
            assertTrue(release.await(30,TimeUnit.SECONDS));
            return phase(o.operation(),"HELD");
        });
        when(directory.inventory(eq("address"),any(Lookup.class),eq(Address.class)))
                .thenReturn(new Address("合成数据"));
        when(directory.inventory(eq("finish"),any(Finish.class),eq(Result.class))).thenAnswer(call -> {
            Finish f = call.getArgument(1);
            if (lostFinish.getAndSet(false)) throw new IllegalStateException("simulated lost response");
            return phase(f.operation(),f.commit() ? "ACTIVE" : "RELEASED");
        });
        when(directory.inventory(eq("abort"),any(Order.class),eq(Result.class))).thenAnswer(call ->
                phase(((Order)call.getArgument(1)).operation(),"RELEASED"));
        coordinator = new TradeReservations(db,directory,json,new DataSourceTransactionManager(ds),mock(TradeDrill.class));

        OperationAudit audit = (actor,type,subject,action,detail) -> {
            long key = db.insert("""
                INSERT INTO operation_event(actor_user_id,actor_kind,subject_type,subject_id,action,detail)
                VALUES(?,'USER',?,?,?,?)
                """, actor.userId(),type,subject,action,detail);
            if (failAudit.getAndSet(false)) throw new IllegalStateException("simulated audit write failure");
            return key;
        };
        var writer = new BookingService(db,new TradeFacts(db,audit),funds,mock(DemoPolicy.class),
                mock(DepositService.class),outbox,audit,events,json,directory,coordinator);
        assistant = new AssistantBookingService(db,writer,directory);
    }

    private int count(String statement, Object... params) {
        return sql.queryForObject(statement,Integer.class,params);
    }

    private void committed(Receipt receipt, BusinessActor actor) {
        assertEquals("REQUESTED",receipt.status());
        assertEquals(id,receipt.requestId());
        assertEquals(future,receipt.startsAt());
        assertEquals(receipt,assistant.lookup(id,actor));
        assertEquals(1,count("SELECT COUNT(*) FROM booking WHERE tenant_user_id=? AND request_id=?",actor.userId(),id.toString()));
        assertEquals(1,count("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='CREATE'",receipt.id()));
        assertEquals(1,count("""
                SELECT COUNT(*) FROM trade_attempt t JOIN inventory_link i USING(operation_id)
                WHERE t.state='DONE' AND t.target_id=? AND i.subject=t.target_id AND i.wanted='ACTIVE'
                AND i.revision=i.applied AND t.funds IS NULL
                """,receipt.id()));
        verifyNoInteractions(funds,events,outbox);
    }

    @Test void eightConfirmationsOneBookingAndOneAudit() throws Exception {
        var tenant = tenant(8101);
        var submit = application(5601);
        assistant.preview(submit.selection(),tenant);
        assertNull(assistant.lookup(id,tenant));
        assertTrue(prepared.isEmpty());
        release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var first = pool.submit(() -> assistant.confirm(submit,tenant));
            try {
                assertTrue(inHold.await(10,TimeUnit.SECONDS));
                List<Future<Integer>> peers = new ArrayList<>();
                for (int i=1;i<8;i++) {
                    peers.add(pool.submit(() -> assertThrows(ResponseStatusException.class,
                            () -> assistant.confirm(submit,tenant)).getStatusCode().value()));
                }
                for (var peer : peers) assertEquals(503,peer.get(12,TimeUnit.SECONDS));
                assertNull(assistant.lookup(id,tenant));
                assertEquals(1,count("SELECT COUNT(*) FROM trade_attempt WHERE scope_key=? AND state='PREPARE'",
                        "B:"+tenant.userId()+":"+id));
            } finally {
                release.countDown();
            }
            // Simulate a client that never received the completed confirmation.
            var created = first.get(10,TimeUnit.SECONDS);
            var recovered = assistant.lookup(id,tenant);
            assertEquals(created,recovered);
            List<Future<Receipt>> replays = new ArrayList<>();
            for (int i=0;i<8;i++) replays.add(pool.submit(() -> assistant.confirm(submit,tenant)));
            for (var peer : replays) assertEquals(recovered,peer.get(10,TimeUnit.SECONDS));
            committed(recovered,tenant);
            assertEquals(1,prepared.size());
            System.out.println("8 concurrent confirmations: 1 created, 7 transient; 8 replays match receipt, 1 audit");
        }
    }

    @Test void scopedIdentityAndChangedSelection() {
        var a = tenant(8102);
        var b = tenant(8103);
        var one = assistant.confirm(application(5602),a);
        assertNull(assistant.lookup(id,b));
        assertEquals(409,assertThrows(ResponseStatusException.class,
                () -> assistant.confirm(application(5603),a)).getStatusCode().value());
        var later = new Selection(82,5602,5,318000,future.plusSeconds(600));
        assertEquals(409,assertThrows(ResponseStatusException.class, () -> assistant.confirm(
                new Confirmation(later,id,DepositService.AMOUNT_FEN,true),a)).getStatusCode().value());
        var two = assistant.confirm(application(5603),b);
        assertNotEquals(one.id(),two.id());
        committed(one,a);
        committed(two,b);
        assertEquals(2,prepared.size());
    }

    @Test void lostInventoryFinishCanBeSynchronizedWithoutAnotherApplication() {
        var a = tenant(8104);
        var command = application(5604);
        lostFinish.set(true);
        var receipt = assistant.confirm(command,a);
        assertEquals(1,count("SELECT COUNT(*) FROM trade_attempt WHERE target_id=? AND state='CONFIRM'",receipt.id()));
        assertEquals(receipt,assistant.lookup(id,a));
        assertEquals(receipt,assistant.confirm(command,a));
        assertEquals(1,prepared.size());
        coordinator.retry(prepared.keySet().iterator().next());
        committed(receipt,a);
    }

    @Test void failedAuditRollsBackThenReleasesAndAllowsSameRequestId() {
        var a = tenant(8105);
        var command = application(5605);
        failAudit.set(true);
        assertThrows(IllegalStateException.class, () -> assistant.confirm(command,a));
        assertNull(assistant.lookup(id,a));
        assertEquals(0,count("SELECT COUNT(*) FROM operation_event WHERE actor_user_id=?",a.userId()));
        assertEquals(1,count("SELECT COUNT(*) FROM trade_attempt WHERE scope_key=? AND state='VOID'",
                "B:"+a.userId()+":"+id));
        var created = assistant.confirm(command,a);
        committed(created,a);
        assertEquals(2,prepared.size());
        verify(directory,times(1)).inventory(eq("abort"),any(Order.class),eq(Result.class));
    }

    @Test void missingConsentAndStaleSelectionNeverGetAnInventoryHold() {
        var a = tenant(8106);
        var valid = application(5606);
        for (var bad : List.of(
                new Confirmation(valid.selection(),id,valid.feeFen(),false),
                new Confirmation(valid.selection(),id,valid.feeFen()+1,true),
                new Confirmation(new Selection(82,5606,4,318000,future),id,valid.feeFen(),true),
                new Confirmation(new Selection(82,5606,5,308000,future),id,valid.feeFen(),true))) {
            assertThrows(ResponseStatusException.class, () -> assistant.confirm(bad,a));
        }
        assertTrue(prepared.isEmpty());
        assertNull(assistant.lookup(id,a));
        assertEquals(0,count("SELECT COUNT(*) FROM trade_attempt WHERE scope_key=?","B:"+a.userId()+":"+id));
        verifyNoInteractions(funds,events,outbox);
    }
}
