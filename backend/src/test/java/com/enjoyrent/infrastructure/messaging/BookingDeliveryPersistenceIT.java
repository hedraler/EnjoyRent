package com.enjoyrent.infrastructure.messaging;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.enjoyrent.booking.mq.BookingOutbox.Task;
import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.booking.mq.BookingMq;
import com.enjoyrent.support.notice.BookingNoticeInbox;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实 MySQL 发件箱故障测试。独立连接制造锁超时，传输替身精确计数网络发送，验证发生故障的事务边界。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BookingDeliveryPersistenceIT {
    private WalletTestDatabase database;
    private JdbcTemplate jdbc;
    private JdbcTransactionManager manager;
    private BookingOutbox outbox;
    private MessageSqlStep sql;
    private BookingMq transport;
    private BookingDelivery delivery;
    private long owner;
    private long tenant;
    private long verified;
    private long property;
    private long unit;

    /** 在随机数据库加载真实约束，创建本类共享的虚构产权与参与人。 */
    @BeforeAll
    void database() throws Exception {
        database = new WalletTestDatabase("create_file_object_table.sql", "create_owner_catalog_tables.sql",
                "create_promotion_tables.sql", "create_booking_tables.sql", "create_support_tables.sql");
        jdbc = new JdbcTemplate(database.source());
        manager = new JdbcTransactionManager(database.source());
        var db = new BusinessStore(jdbc);
        owner = db.insert("INSERT INTO app_user(username,password_hash) VALUES('owner','fixture')");
        tenant = db.insert("INSERT INTO app_user(username,password_hash) VALUES('tenant','fixture')");
        verified = db.insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(REPEAT('a',64),'虚构')");
        property = db.insert("""
                INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key)
                VALUES(?,?,'WHOLE',REPEAT('b',64))
                """, owner, verified);
        unit = db.insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'WHOLE')", property);
    }

    /** 每项用例单独统计投递次数，数据保留真实外键及行锁。 */
    @BeforeEach
    void services() {
        outbox = spy(new BookingOutbox(jdbc));
        sql = new MessageSqlStep(jdbc, manager);
        transport = mock(BookingMq.class);
        when(transport.isReady()).thenReturn(true);
        delivery = new BookingDelivery(outbox, sql, transport);
    }

    /** 关闭用例临时后台执行器。 */
    @AfterEach
    void closeWorkers() {
        delivery.close();
    }

    /** 释放连接并清理本类的随机库。 */
    @AfterAll
    void cleanup() throws Exception {
        if (database != null) {
            database.close();
        }
    }

    /** 使用独立行锁让前两次回写真实返回 1205，第三次提交，其他预约不重新发送。 */
    @Test
    void twoRealLockTimeoutsThenSuccessSendOnlyOnce() throws Exception {
        Task task = fixture(true);
        Task other = fixture(true);
        delivery.deliver(other);
        CountDownLatch twoFailures = new CountDownLatch(2);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
            attempts.incrementAndGet();
            try {
                return invocation.callRealMethod();
            } catch (DataAccessException failure) {
                if (MessageSqlStep.lockTimedOut(failure)) {
                    twoFailures.countDown();
                }
                throw failure;
            }
        }).when(outbox).markSent(task);
        try (Connection lock = lock("booking_outbox", task); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = pool.submit(() -> delivery.deliver(task));
            try {
                assertThat(twoFailures.await(10, TimeUnit.SECONDS)).isTrue();
            } finally {
                lock.rollback();
            }
            running.get(5, TimeUnit.SECONDS);
        }
        assertThat(attempts.get()).isEqualTo(3);
        verify(transport, times(1)).send(eq(task), any());
        verify(transport, times(1)).send(eq(other), any());
        assertThat(outbox.load(task).sent()).isTrue();
        assertThat(outbox.load(new Task(task.bookingId(), null)).sent()).isFalse();
    }

    /** 持续锁超时最多执行四次，人工恢复同一进程已确认的任务只回写数据库。 */
    @Test
    void exhaustionAndTargetedReplayKeepBrokerConfirmation() throws Exception {
        Task task = fixture(true);
        try (Connection lock = lock("booking_outbox", task)) {
            delivery.deliver(task);
            verify(outbox, times(4)).markSent(task);
            verify(transport, times(1)).send(eq(task), any());
            assertThat(outbox.load(task).sent()).isFalse();
            lock.rollback();
        }
        assertThat(delivery.replay(task.key())).isTrue();
        org.awaitility.Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() -> outbox.load(task).sent());
        verify(outbox, times(5)).markSent(task);
        verify(transport, times(1)).send(eq(task), any());
        assertThat(jdbc.queryForObject("SELECT attempts FROM booking_outbox WHERE booking_id=?",
                Integer.class, task.bookingId())).isZero();
    }

    /** 模拟 SEND_OK 后丢失进程内状态，恢复补发同一事件，收件箱保留第一次已读时间。 */
    @Test
    void restartAfterConfirmedSendPreservesReadNotice() throws Exception {
        Task task = fixture(true);
        Task historical = fixture(false);
        var inbox = new BookingNoticeInbox(outbox, sql, jdbc);
        doAnswer(invocation -> {
            BookingOutbox.Delivery payload = invocation.getArgument(1);
            inbox.receive(task.key(), payload.notice());
            return "confirmed";
        }).when(transport).send(eq(task), any());
        doThrow(new AssertionError("模拟进程在确认后退出")).doCallRealMethod().when(outbox).markSent(task);
        assertThatThrownBy(() -> delivery.deliver(task)).isInstanceOf(AssertionError.class);
        jdbc.update("UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE event_id=?", task.noticeEventId());
        var readAt = jdbc.queryForObject("SELECT read_at FROM notification WHERE event_id=?",
                java.sql.Timestamp.class, task.noticeEventId());
        jdbc.update("UPDATE booking SET status='PAID' WHERE id=?", task.bookingId());
        delivery.close();
        delivery = new BookingDelivery(outbox, sql, transport);
        delivery.recover(true);
        verify(transport, times(2)).send(eq(task), any());
        assertThat(outbox.load(task).sent()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE user_id=? AND event_id=?",
                Long.class, tenant, task.noticeEventId())).isOne();
        assertThat(jdbc.queryForObject("SELECT read_at FROM notification WHERE event_id=?",
                java.sql.Timestamp.class, task.noticeEventId())).isEqualTo(readAt);
        assertThat(jdbc.queryForObject("SELECT accept_notice_status FROM booking_outbox WHERE booking_id=?",
                String.class, historical.bookingId())).isNull();
    }

    /** 预约行被付款事务锁住时，接受通知仍能回写独立发件箱，不修改预约版本。 */
    @Test
    void bookingLockDoesNotBlockOutboxWrite() throws Exception {
        Task task = fixture(true);
        try (Connection lock = lock("booking", task)) {
            delivery.deliver(task);
            assertThat(outbox.load(task).sent()).isTrue();
            verify(outbox, times(1)).markSent(task);
            assertThat(jdbc.queryForObject("SELECT version FROM booking WHERE id=?", Integer.class,
                    task.bookingId())).isZero();
            lock.rollback();
        }
    }

    /** 通知任务被执行器拒绝时，付款超时任务仍从同一次提交事件独立入队并发送。 */
    @Test
    void noticeExecutorRejectionLeavesOnlyNoticePending() throws Exception {
        Task task = fixture(true);
        var noticeWorkers = (java.util.concurrent.ExecutorService)
                org.springframework.test.util.ReflectionTestUtils.getField(delivery, "notices");
        noticeWorkers.shutdown();
        delivery.afterCommit(new BookingOutbox.Accepted(task.bookingId(), task.noticeEventId()));
        Task timeout = new Task(task.bookingId(), null);
        org.awaitility.Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() -> outbox.load(timeout).sent());
        verify(transport, times(1)).send(eq(timeout), any());
        verify(transport, never()).send(eq(task), any());
        assertThat(outbox.load(task).sent()).isFalse();
    }

    /** 错误正文、丢失事件及非 1205 的数据库错误只执行一次。 */
    @Test
    void malformedEventAndUnrelatedSqlErrorsAreNotRetried() {
        Task task = fixture(true);
        var correct = outbox.load(task).notice();
        var wrong = new BookingOutbox.Notice(correct.eventId(), correct.eventType(), correct.schemaVersion(),
                correct.operationEventId(), correct.bookingId(), owner, correct.occurredAt(), correct.paymentDeadline());
        assertThatThrownBy(() -> new BookingNoticeInbox(outbox, sql, jdbc).receive(task.key(), wrong))
                .isInstanceOf(IllegalArgumentException.class);
        AtomicInteger attempts = new AtomicInteger();
        assertThatThrownBy(() -> sql.run(task, "test", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException(new SQLException("different code", "40001", 1213));
        })).isInstanceOf(IllegalStateException.class);
        assertThat(attempts.get()).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE event_id=?", Integer.class,
                task.noticeEventId())).isZero();
    }

    /** 在真实旧版发件箱上执行增量，核对旧标志、确认时间、历史空值和新约束。 */
    @Test
    void migrationPreservesPreviouslySentAndPendingTimeouts() throws Exception {
        try (var legacy = new WalletTestDatabase()) {
            var old = new JdbcTemplate(legacy.source());
            old.execute("CREATE TABLE booking(id BIGINT PRIMARY KEY)");
            old.execute("CREATE TABLE operation_event(id BIGINT PRIMARY KEY)");
            old.execute("""
                    CREATE TABLE booking_outbox(booking_id BIGINT PRIMARY KEY, deliver_at TIMESTAMP(3) NOT NULL,
                        sent BOOLEAN NOT NULL DEFAULT FALSE, attempts INT NOT NULL DEFAULT 0, sent_at TIMESTAMP(3),
                        FOREIGN KEY(booking_id) REFERENCES booking(id))
                    """);
            old.update("INSERT INTO booking VALUES (1),(2)");
            old.update("INSERT INTO operation_event VALUES (8)");
            old.update("INSERT INTO booking_outbox VALUES(1,'2026-01-01',TRUE,2,'2026-01-01'),(2,'2026-01-02',FALSE,0,NULL)");
            var directory = java.nio.file.Files.isDirectory(java.nio.file.Path.of("infra/sql"))
                    ? java.nio.file.Path.of("infra/sql") : java.nio.file.Path.of("../infra/sql");
            old.execute(java.nio.file.Files.readString(directory.resolve("migrate_booking_accept_notice.sql")));
            assertThat(old.queryForObject("""
                    SELECT COUNT(*) FROM booking_outbox WHERE accept_notice_status IS NULL AND accept_notice_event_id IS NULL
                      AND ((booking_id=1 AND sent AND attempts=2 AND sent_at='2026-01-01')
                      OR (booking_id=2 AND NOT sent AND attempts=0 AND sent_at IS NULL))
                    """, Integer.class)).isEqualTo(2);
            assertThatThrownBy(() -> old.update("UPDATE booking_outbox SET accept_notice_status='PENDING' WHERE booking_id=2"))
                    .isInstanceOf(DataAccessException.class);
            old.update("UPDATE booking_outbox SET accept_notice_status='PENDING', accept_notice_event_id=8 WHERE booking_id=2");
            assertThatThrownBy(() -> old.update("UPDATE booking_outbox SET accept_notice_status='pending' WHERE booking_id=2"))
                    .isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> old.update("UPDATE booking_outbox SET accept_notice_event_id=9 WHERE booking_id=2"))
                    .isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> old.update("UPDATE booking_outbox SET accept_notice_status='SENT', accept_notice_event_id=8 WHERE booking_id=1"))
                    .isInstanceOf(DataAccessException.class);
        }
    }

    /** 登记一笔可恢复的测试预约，允许以空通知标记模拟迁移前的行。 */
    private Task fixture(boolean asyncNotice) {
        return new TransactionTemplate(manager).execute(status -> {
            var db = new BusinessStore(jdbc);
            long booking = db.insert("""
                    INSERT INTO booking(unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,
                        request_id,starts_at,status,property_snapshot_json,payment_deadline)
                    VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(3)+INTERVAL 1 DAY,'ACCEPTED','{}',
                        UTC_TIMESTAMP(3)+INTERVAL 15 MINUTE)
                    """, unit, property, tenant, owner, verified, UUID.randomUUID().toString());
            long audit = db.insert("""
                    INSERT INTO operation_event(actor_user_id,actor_kind,subject_type,subject_id,action,detail)
                    VALUES(?,'USER','BOOKING',?,'ACCEPT','虚构接受')
                    """, owner, booking);
            outbox.register(booking, asyncNotice ? audit : null);
            return new Task(booking, asyncNotice ? audit : null);
        });
    }

    /** 用独立物理连接锁定指定测试行，调用方显式回滚释放该锁。 */
    private Connection lock(String table, Task task) throws SQLException {
        String query = table.equals("booking") ? "SELECT id FROM booking WHERE id=? FOR UPDATE"
                : "SELECT booking_id FROM booking_outbox WHERE booking_id=? FOR UPDATE";
        Connection connection = database.source().getConnection();
        try {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(query)) {
                statement.setLong(1, task.bookingId());
                try (var result = statement.executeQuery()) {
                    assertThat(result.next()).isTrue();
                }
            }
            return connection;
        } catch (SQLException | RuntimeException | Error failure) {
            connection.close();
            throw failure;
        }
    }
}
