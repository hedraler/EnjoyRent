package com.enjoyrent.admin;

import com.enjoyrent.common.business.AuditReader;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.AuditTrail.Batch;
import com.enjoyrent.transport.AuditTrail.Cursor;
import com.enjoyrent.transport.AuditTrail.Event;
import com.enjoyrent.transport.Delegation;
import com.enjoyrent.transport.InternalClient;
import com.enjoyrent.transport.Trust;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证管理端并行查询的权限边界和失败语义。用并发闩锁验证任务重叠，避免用耗时阈值猜测并发。 */
class AdminReadsTest {
    private final AdminReads reads = new AdminReads();
    private final InternalClient rpc = mock(InternalClient.class);
    private final BusinessStore db = mock(BusinessStore.class);
    private final AuditReader reader = mock(AuditReader.class);
    private final AdminOperations operations = new AdminOperations(db, null, null, rpc, null, reads);
    private final AuditController audit = new AuditController(reader, rpc, reads);
    private final BusinessActor admin = new BusinessActor(8, Set.of("ROLE_ADMIN"));
    private final String trace = UUID.randomUUID().toString();

    /** 每个请求绑定自己的委托，调用线程本身不能被工作线程的清理影响。 */
    @BeforeEach
    void setup() {
        var identity = new Trust.Identity(8, "sample", "test", List.of("ADMIN"), Instant.now().plusSeconds(60));
        Delegation.start(new Trust.Verified("gateway", identity, trace, "nonce", "local"));
        when(db.one(contains("FROM owner_application"))).thenReturn(new BusinessStore.Row(Map.of(
                "owners", 1L, "housing", 2L, "creators", 4L, "accounts", 9L)));
    }

    /** 测试完成后释放执行器和当前请求。 */
    @AfterEach
    void finish() {
        reads.close();
        Delegation.finish();
    }

    /** 构造已通过安全链的管理员身份。 */
    private JwtAuthenticationToken jwt() {
        var token = Jwt.withTokenValue("sample").subject("8").header("alg", "RS256").build();
        return new JwtAuthenticationToken(token, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    }

    /** 检查线程上下文，并要求所有来源都已发起请求，不允许回退为串行。 */
    private void together(CountDownLatch entered) throws InterruptedException {
        assertEquals(8L, Delegation.actor().id());
        assertEquals(trace, Delegation.trace());
        assertEquals(List.of("ADMIN"), Delegation.actor().roles());
        entered.countDown();
        assertTrue(entered.await(2, TimeUnit.SECONDS));
    }

    /** 模拟不同服务各自提交的统计，验证下标与界面口径不变。 */
    private long[] counts(String name) {
        return switch (name) {
            case "property" -> new long[]{3, 10};
            case "promotion" -> new long[]{11, 12};
            case "trade" -> new long[]{5, 6, 7, 8, 13, 14, 15};
            default -> throw new IllegalArgumentException(name);
        };
    }

    /** 统计三路并行，用户库在原线程只查询一次。 */
    @Test
    void overviewCombinesCompleteCounts() {
        var entered = new CountDownLatch(3);
        var main = Thread.currentThread();
        when(rpc.call(anyString(), eq("/internal/overview"), eq(true), eq(long[].class))).thenAnswer(call -> {
            assertNotSame(main, Thread.currentThread());
            together(entered);
            return counts(call.getArgument(0));
        });
        var row = operations.overview(admin);
        assertEquals(new AdminOperations.Overview(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15,
                row.asOf()), row);
        assertEquals(trace, Delegation.trace());
        verify(db).one(contains("FROM owner_application"));
        verifyNoMoreInteractions(db);
    }

    /** 权限不足或委托错位时不得启动数据库与跨服务查询。 */
    @Test
    void rejectsUnverifiedReaders() {
        for (var actor : List.of(new BusinessActor(8, Set.of("ROLE_TENANT")),
                new BusinessActor(9, Set.of("ROLE_ADMIN")))) {
            assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                    () -> operations.overview(actor)).getStatusCode());
        }
        verifyNoInteractions(rpc, db);
    }

    /** 部分统计不允许以零值补齐，下游明确拒绝也不降级为一般报错。 */
    @Test
    void missingOrDeniedCountsDoNotBecomeZero() {
        var run = new AtomicInteger();
        when(rpc.call(anyString(), eq("/internal/overview"), eq(true), eq(long[].class))).thenAnswer(call -> {
            String name = call.getArgument(0);
            if (!name.equals("trade")) {
                return counts(name);
            }
            return switch (run.getAndIncrement()) {
                case 0 -> new long[]{1};
                case 1 -> new long[]{1, 2, 3, 4, -1, 6, 7};
                default -> throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            };
        });
        for (var code : List.of(HttpStatus.SERVICE_UNAVAILABLE, HttpStatus.SERVICE_UNAVAILABLE, HttpStatus.FORBIDDEN)) {
            assertEquals(code, assertThrows(ResponseStatusException.class, () -> operations.overview(admin)).getStatusCode());
        }
    }

    /** 生成同一时间戳的审计事件，验证按来源与主键稳定排序。 */
    private Event event(String name, long id) {
        return new Event(name, id, 8L, "USER", "ACCOUNT", 5, "TEST", "", Instant.EPOCH);
    }

    /** 六个下游的首批窗口同时在途，归并仍由全局排序决定。 */
    @Test
    void allAuditSourcesOverlapWithoutChangingOrder() {
        var entered = new CountDownLatch(6);
        when(reader.local(any(), any())).thenReturn(new Batch(List.of(event("user", 2)), 1));
        when(rpc.call(anyString(), eq("/internal/admin/events"), any(), eq(Batch.class))).thenAnswer(call -> {
            together(entered);
            return new Batch(List.of(event(call.getArgument(0), 1)), 1);
        });
        var page = audit.events(jwt(), 1, 4).data();
        assertEquals(7, page.total());
        assertEquals(List.of("user", "wallet", "trade", "search"), page.items().stream().map(Event::service).toList());
    }

    /** 深页仅向仍有余量的来源发起游标续读，防止重复计入总数。 */
    @Test
    void readsMoreOnlyFromRemainingSources() {
        when(reader.local(any(), any())).thenReturn(new Batch(List.of(), 0));
        when(rpc.call(anyString(), eq("/internal/admin/events"), any(), eq(Batch.class))).thenAnswer(call -> {
            String name = call.getArgument(0);
            Cursor cursor = call.getArgument(2);
            if (!name.equals("trade")) {
                return new Batch(List.of(), 0);
            }
            if (cursor.before() == null) {
                return new Batch(IntStream.range(0, 200).mapToObj(i -> event("trade", 204 - i)).toList(), 204);
            }
            assertEquals(new Cursor(Instant.EPOCH, 5, 200), cursor);
            return new Batch(List.of(event("trade", 4), event("trade", 3), event("trade", 2), event("trade", 1)), 0);
        });
        var page = audit.events(jwt(), 51, 4).data();
        assertEquals(204, page.total());
        assertEquals(List.of(4L, 3L, 2L, 1L), page.items().stream().map(Event::id).toList());
        verify(rpc, times(7)).call(anyString(), eq("/internal/admin/events"), any(), eq(Batch.class));
    }

    /** 缺少流水或错置来源都不能作为成功的审计页返回。 */
    @Test
    void rejectsMissingAndMisattributedEvents() {
        when(reader.local(any(), any())).thenReturn(new Batch(List.of(), 0));
        when(rpc.call(anyString(), eq("/internal/admin/events"), any(), eq(Batch.class)))
                .thenReturn(new Batch(List.of(event("user", 1)), 1));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                () -> audit.events(jwt(), 1, 4)).getStatusCode());
    }

    /** 收到顺序错误、重复事件或落在游标之前的重复行时，不能静默拼成看似正确的审计页。 */
    @Test
    void rejectsMisorderedOrRepeatedAuditEntries() {
        when(reader.local(any(), any())).thenReturn(new Batch(List.of(), 0));
        var phase = new AtomicInteger();
        when(rpc.call(anyString(), eq("/internal/admin/events"), any(), eq(Batch.class))).thenAnswer(call -> {
            String name = call.getArgument(0);
            if (!name.equals("trade")) {
                return new Batch(List.of(), 0);
            }
            Cursor cursor = call.getArgument(2);
            if (phase.get() < 2) {
                return new Batch(List.of(event(name, 4), event(name, 4 + phase.get())), 2);
            }
            if (cursor.before() == null) {
                return new Batch(IntStream.range(0, 200).mapToObj(i -> event(name, 201 - i)).toList(), 201);
            }
            return new Batch(List.of(event(name, cursor.id())), 0);
        });
        for (int i = 0; i < 3; i++) {
            phase.set(i);
            int page = i < 2 ? 1 : 51;
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
                    () -> audit.events(jwt(), page, 4)).getStatusCode());
        }
    }

    /** 一个来源失败时取消已发出的慢查询，同时保留请求线程的管理员上下文。 */
    @Test
    void cancelsOutstandingReadOnFailure() throws InterruptedException {
        var started = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var failure = assertThrows(ResponseStatusException.class, () ->
                reads.collect(admin, List.of("slow", "failed"), name -> {
                    if ("user".equals(name)) {
                        return name;
                    }
                    try {
                        if ("slow".equals(name)) {
                            started.countDown();
                            new CountDownLatch(1).await(8, TimeUnit.SECONDS);
                        } else {
                            assertTrue(started.await(2, TimeUnit.SECONDS));
                            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                        }
                    } catch (InterruptedException interrupted) {
                        cancelled.countDown();
                        Thread.currentThread().interrupt();
                    }
                    return name;
                }));
        assertEquals(HttpStatus.FORBIDDEN, failure.getStatusCode());
        assertTrue(cancelled.await(2, TimeUnit.SECONDS));
        assertEquals(trace, Delegation.trace());
    }

    /** 并发请求的追踪号、操作人与原调用线程不串用，后续任务仍使用当前请求的身份。 */
    @Test
    void isolatesSimultaneousDelegations() throws Exception {
        try (var callers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var entered = new CountDownLatch(6);
            var requests = LongStream.rangeClosed(100, 105).mapToObj(id -> callers.submit(() -> {
                String token = UUID.randomUUID().toString();
                var who = new BusinessActor(id, Set.of("ROLE_ADMIN"));
                var identity = new Trust.Identity(id, "sample", "test", List.of("ADMIN"), Instant.now().plusSeconds(60));
                Delegation.start(new Trust.Verified("gateway", identity, token, "nonce", "local"));
                try {
                    var values = reads.collect(who, List.of("trade"), name -> {
                        if ("trade".equals(name)) {
                            entered.countDown();
                            try {
                                assertTrue(entered.await(2, TimeUnit.SECONDS));
                            } catch (InterruptedException interrupted) {
                                throw new AssertionError(interrupted);
                            }
                        }
                        return Delegation.trace() + "/" + Delegation.actor().id();
                    });
                    String expected = token + "/" + id;
                    assertEquals(Map.of("trade", expected, "user", expected), values);
                } finally {
                    Delegation.finish();
                }
            })).toList();
            for (var result : requests) {
                result.get(6, TimeUnit.SECONDS);
            }
        }
        assertEquals(trace, Delegation.trace());
    }
    /** 队列满时不在调用线程执行额外请求，也不返回部分统计。 */
    @Test
    void refusesExcessWorkWithoutRunningItOnCaller() {
        var caller = Thread.currentThread();
        var callerReads = new AtomicInteger();
        try (var limited = new AdminReads(1, 1, Duration.ofSeconds(4))) {
            var failure = assertThrows(ResponseStatusException.class, () ->
                    limited.collect(admin, List.of("a", "b", "c"), name -> {
                        if (Thread.currentThread() == caller) {
                            callerReads.incrementAndGet();
                            return name;
                        }
                        try {
                            new CountDownLatch(1).await(6, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                        return name;
                    }));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, failure.getStatusCode());
            assertEquals(0, callerReads.get());
        }
    }

    /** 本地等待消耗全部期限后，不能因远程结果已排在完成队列中就返回过期结果。 */
    @Test
    void expiredCollectionCannotAcceptAlreadyQueuedResults() {
        try (var limited = new AdminReads(1, 1, Duration.ofMillis(100))) {
            var failure = assertThrows(ResponseStatusException.class, () ->
                    limited.collect(admin, List.of("trade"), name -> {
                        if ("user".equals(name)) {
                            try {
                                Thread.sleep(175);
                            } catch (InterruptedException interrupted) {
                                throw new AssertionError(interrupted);
                            }
                        }
                        return name;
                    }));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, failure.getStatusCode());
        }
    }
}
