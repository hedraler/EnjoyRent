package com.enjoyrent.wallet;

import com.enjoyrent.fixture.LocalBroker;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

import com.enjoyrent.booking.dto.BookingContracts.Action;
import com.enjoyrent.booking.dto.BookingContracts.Create;
import com.enjoyrent.booking.mq.*;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.support.notice.BookingNoticeInbox;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.wallet.dto.WalletContracts.TopUp;
import com.enjoyrent.wallet.service.WalletDemoService;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** 真实 MySQL 与 Broker 的一期恢复验收。在模块化单体的生产事务与监听器上验证断连、崩溃、重复投递和锁等待。 */
@SpringJUnitConfig({WorkflowPersistenceIT.Config.class, BookingMqTestClock.class, BookingDelivery.class, BookingMq.class,
        BookingNoticeInbox.class, MessageSqlStep.class, RocketMqClients.class})
@TestPropertySource(properties = {"app.booking.mq-enabled=true", "app.booking.jobs-enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BookingBrokerRecoveryIT {
    @Autowired BookingService bookings;
    @Autowired BookingDelivery delivery;
    @Autowired RocketMqClients clients;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("bookingNoticeSubscription")
    RocketSubscription noticeRoute;
    @Autowired PromotionService promotion;
    @Autowired WalletDemoService wallets;
    @Autowired WalletTestDatabase database;
    @Autowired BusinessStore db;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @MockitoSpyBean BookingOutbox outbox;
    @MockitoSpyBean BookingMq mq;
    @MockitoSpyBean BookingNoticeInbox inbox;

    /** 强制所有真实消息使用本次创建的普通和延时主题，禁用业务到期补查。 */
    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry properties) {
        String topic = isolatedTopic();
        properties.add("app.booking.namesrv", () -> LocalBroker.NAMESERVER);
        properties.add("app.booking.topic", () -> topic);
        properties.add("app.booking.group-prefix", () -> topic);
        properties.add("app.booking.notice-topic", () -> topic + "-notice");
        properties.add("app.booking.notice-group", () -> topic + "-inbox");
    }

    /** 只接受隔离验收脚本创建的随机主题前缀。 */
    private static String isolatedTopic() {
        String topic = System.getenv("WORKFLOW_TEST_TOPIC");
        if (topic == null || !topic.matches("enjoy-rent-accept-[0-9a-f]{16}")) {
            throw new IllegalStateException("本测试需通过一期验收脚本建立隔离 Topic");
        }
        return topic;
    }

    /** 在 Broker 暂不可达时正常提交；确认后的进程崩溃、两次真实锁超时及迟到付款检查都不重复业务效果。 */
    @Test
    void brokerRestartRecoveryAndLockContention() throws Exception {
        var owner = actor("OWNER");
        var tenant = actor("TENANT");
        long unit = property(owner);
        try (var offline = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            assertThat(offline.getLocalPort()).isBetween(30000, 65535);
            offline.setSoTimeout(10000);
            ReflectionTestUtils.setField(clients, "namesrv", "127.0.0.1:" + offline.getLocalPort());
            clients.start();
            try (var peer = offline.accept()) {
                assertThat(peer.getInetAddress().isLoopbackAddress()).isTrue();
                assertThat(peer.getLocalPort()).isEqualTo(offline.getLocalPort());
                System.out.printf("BOOKING_OFFLINE_LISTENER bound=%d accepted=%d loopback=true%n",
                        offline.getLocalPort(), peer.getLocalPort());
                // 断开实际客户端的首次握手，模拟本实例到 MQ 的网络中断。
            }
        }
        jdbc.execute("""
                CREATE TRIGGER fixture_mq_deadline BEFORE UPDATE ON booking FOR EACH ROW
                SET NEW.payment_deadline=IF(OLD.status='REQUESTED' AND NEW.status='ACCEPTED',
                    UTC_TIMESTAMP(3)+INTERVAL 8 SECOND, NEW.payment_deadline)
                """);
        long paid = create(unit, tenant);
        bookings.accept(paid, new Action(0, "离线接受"), owner);
        var notice = notice(paid);
        assertThat(outbox.load(notice).sent()).isFalse();
        assertThat(noticeCount(notice)).isZero();
        bookings.pay(paid, tenant);
        crashAfterSend(notice);
        assertThat(outbox.load(notice).sent()).isFalse();
        // 状态库与 Topic 保留，下一次连接成功时触发正式启动恢复监听器。
        ReflectionTestUtils.setField(clients, "namesrv", LocalBroker.NAMESERVER);
        await().atMost(Duration.ofSeconds(100)).until(() -> outbox.load(notice).sent()
                && noticeCount(notice) == 1 && checked(paid));
        verify(inbox, timeout(30000).atLeast(2)).receive(eq(notice.key()), any());
        assertThat(noticeCount(notice)).isOne();
        assertThat(bookings.detail(paid, tenant).status()).isEqualTo("PAID");
        assertThat(count("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=?", paid)).isOne();

        long unpaid = create(unit, actor("TENANT"));
        CountDownLatch published = new CountDownLatch(1);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch timeouts = new CountDownLatch(2);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
            if (attempts.incrementAndGet() == 1) {
                published.countDown();
                if (!locked.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("独立锁定连接未就绪");
                }
            }
            try {
                return invocation.callRealMethod();
            } catch (DataAccessException failure) {
                if (failure.getMostSpecificCause() instanceof java.sql.SQLException sql && sql.getErrorCode() == 1205) {
                    timeouts.countDown();
                }
                throw failure;
            }
        }).when(outbox).markSent(argThat(task -> task != null && task.bookingId() == unpaid && task.isNotice()));
        var controller = new com.enjoyrent.booking.controller.BookingController(bookings,
                mock(com.enjoyrent.booking.service.LeaseService.class), mock(com.enjoyrent.booking.service.RewardService.class));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("fixture")
                .header("alg", "RS256").subject(Long.toString(owner.userId())).build();
        var principal = new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(
                jwt, List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_OWNER")));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/bookings/{id}/accept", unpaid).principal(principal)
                        .contentType("application/json").content("{\"version\":0,\"reason\":\"在线接受\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        assertThat(published.await(10, TimeUnit.SECONDS)).isTrue();
        try (Connection lock = database.source().getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.prepareStatement("SELECT booking_id FROM booking_outbox WHERE booking_id=? FOR UPDATE")) {
                statement.setLong(1, unpaid);
                try (var row = statement.executeQuery()) {
                    assertThat(row.next()).isTrue();
                }
            }
            locked.countDown();
            try {
                assertThat(timeouts.await(10, TimeUnit.SECONDS)).isTrue();
            } finally {
                lock.rollback();
            }
        }
        var unpaidNotice = notice(unpaid);
        await().atMost(Duration.ofSeconds(55)).until(() -> outbox.load(unpaidNotice).sent()
                && noticeCount(unpaidNotice) == 1 && checked(unpaid));
        assertThat(attempts.get()).isEqualTo(3);
        verify(mq, times(1)).send(eq(unpaidNotice), any());
        assertThat(jdbc.queryForObject("SELECT status FROM booking WHERE id=?", String.class, unpaid)).isEqualTo("EXPIRED");
        assertThat(count("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='PAYMENT_TIMEOUT'",
                unpaid)).isOne();
        verifyManualReplayAndConsumerRetry(owner, unit);
        verifyNoticeGroupOutage(owner, unit);
    }

    /** 首次发出前失败，按原事件重试。消费者首次拒收后，只有真实 Broker 再次投递才会完成通知。 */
    private void verifyManualReplayAndConsumerRetry(BusinessActor owner, long unit) throws Exception {
        long id = create(unit, actor("TENANT"));
        doThrow(new IllegalStateException("fixture: before first notice send")).doCallRealMethod()
                .when(mq).send(argThat(task -> task != null && task.bookingId() == id && task.isNotice()), any());
        bookings.accept(id, new Action(0, "按原事件恢复通知"), owner);
        var pending = notice(id);
        await().atMost(Duration.ofSeconds(40)).until(() -> checked(id));
        verify(mq, times(1)).send(eq(pending), any());
        assertThat(outbox.load(pending).sent()).isFalse();
        assertThat(noticeCount(pending)).isZero();
        doThrow(new IllegalStateException("fixture: reject first delivery")).doCallRealMethod()
                .when(inbox).receive(eq(pending.key()), any());
        assertThat(delivery.replay(pending.key())).isTrue();
        await().atMost(Duration.ofSeconds(55)).until(() -> outbox.load(pending).sent() && noticeCount(pending) == 1);
        verify(mq, times(2)).send(eq(pending), any());
        verify(inbox, times(2)).receive(eq(pending.key()), any());
        var api = noticeConsumer().getDefaultMQPushConsumerImpl().getmQClientFactory().getMQClientAPIImpl();
        long retries = api.getTopicStatsInfo(LocalBroker.ADDRESS, "%RETRY%" + noticeRoute.group(), 5000)
                .getOffsetTable().values().stream().mapToLong(offset -> offset.getMaxOffset()).sum();
        assertThat(retries).isPositive();
        System.out.printf("BOOKING_MANUAL_REPLAY=%s BROKER_RETRIES=%d NOTICES=1%n", pending.key(), retries);
    }

    /** 按通知消费组定位实际订阅客户端，供重试统计和消费暂停后的积压恢复验证使用。 */
    private org.apache.rocketmq.client.consumer.DefaultMQPushConsumer noticeConsumer() {
        var consumers = (List<?>) ReflectionTestUtils.getField(clients, "consumers");
        return consumers.stream().map(org.apache.rocketmq.client.consumer.DefaultMQPushConsumer.class::cast)
                .filter(client -> client.getConsumerGroup().equals(noticeRoute.group())).findFirst().orElseThrow();
    }

    /** 单独停掉通知组，检查接受审计、预算和超时投递，再恢复同组订阅读取积压。 */
    private void verifyNoticeGroupOutage(BusinessActor owner, long unit) throws Exception {
        var noticeConsumer = noticeConsumer();
        var api = noticeConsumer.getDefaultMQPushConsumerImpl().getmQClientFactory().getMQClientAPIImpl();
        noticeConsumer.shutdown();
        var tenant = actor("TENANT");
        var creator = actor("CREATOR");
        var offer = promotion.offer(new Offer(unit, 2000, 0, Instant.now().plus(Duration.ofDays(2)),
                UUID.randomUUID()), creator);
        var active = promotion.decide(offer.id(), new Decision(offer.version(), true, "独立接收组验收"), owner);
        var post = promotion.publish(new PostInput("验收推广", "通知组暂停期间", List.of(), active.id()), creator);
        promotion.touch(post.id(), tenant);
        wallets.topUp(new TopUp("SMALL", UUID.randomUUID()), owner);
        long id = create(unit, tenant);
        var accepted = bookings.accept(id, new Action(0, "通知组暂停时接受"), owner);
        var pending = notice(id);
        assertThat(accepted.arrivalReservationId()).isNotNull();
        assertThat(accepted.paymentDeadline()).isEqualTo(outbox.load(pending).deadline());
        assertThat(count("SELECT COUNT(*) FROM wallet_reservation WHERE id=? AND amount_fen=2000",
                accepted.arrivalReservationId())).isOne();
        await().atMost(Duration.ofSeconds(40)).until(() -> outbox.load(pending).sent()
                && outbox.load(new BookingOutbox.Task(id, null)).sent() && checked(id));
        assertThat(noticeCount(pending)).isZero();
        long backlog = api.getConsumeStats(LocalBroker.ADDRESS, noticeRoute.group(), noticeRoute.topic(), 5000).computeTotalDiff();
        assertThat(backlog).isPositive();
        var beans = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        beans.registerSingleton("notice", noticeRoute);
        var resumed = new RocketMqClients(beans.getBeanProvider(RocketSubscription.class), event -> {},
                new tools.jackson.databind.ObjectMapper());
        ReflectionTestUtils.setField(resumed, "group", isolatedTopic() + "-rejoin");
        ReflectionTestUtils.setField(resumed, "namesrv", LocalBroker.NAMESERVER);
        try {
            long start = System.nanoTime();
            resumed.start();
            await().atMost(Duration.ofSeconds(45)).until(() -> noticeCount(pending) == 1);
            long recoveredMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            await().atMost(Duration.ofSeconds(20)).until(() -> api.getConsumeStats(
                    LocalBroker.ADDRESS, noticeRoute.group(), noticeRoute.topic(), 5000).computeTotalDiff() == 0);
            System.out.printf("BOOKING_NOTICE_BACKLOG=%d AFTER_RECOVERY=0 INBOX_RECOVERY_MS=%d BOOKING_ID=%d EVENT=%s%n",
                    backlog, recoveredMs, id, pending.key());
        } finally {
            resumed.close();
        }
    }

    /** 异步配置下预算不足或原推广失效，接受审计、预算预留与两项待办都随事务回滚。 */
    @Test
    void insufficientFundsAndRevokedAuthorizationRollback() {
        var owner = actor("OWNER");
        var tenant = actor("TENANT");
        var creator = actor("CREATOR");
        long unit = property(owner);
        var offer = promotion.offer(new Offer(unit, 2000, 0, Instant.now().plus(Duration.ofDays(3)),
                UUID.randomUUID()), creator);
        var active = promotion.decide(offer.id(), new Decision(offer.version(), true, "测试授权"), owner);
        var post = promotion.publish(new PostInput("虚构推广", "测试预约来源", List.of(), active.id()), creator);
        promotion.touch(post.id(), tenant);
        long id = create(unit, tenant);
        assertThatThrownBy(() -> bookings.accept(id, new Action(0, "预算不足"), owner))
                .isInstanceOfSatisfying(ResponseStatusException.class, failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        assertRolledBack(id);
        wallets.topUp(new TopUp("SMALL", UUID.randomUUID()), owner);
        promotion.revoke(active.id(), new Hide(active.version(), "撤消测试授权"), creator);
        assertThatThrownBy(() -> bookings.accept(id, new Action(0, "授权已失效"), owner))
                .isInstanceOfSatisfying(ResponseStatusException.class, failure -> assertThat(failure.getStatusCode().value()).isEqualTo(409));
        assertRolledBack(id);
    }

    /** 逐项检查接受事务的权威状态与资金分录。 */
    private void assertRolledBack(long id) {
        assertThat(jdbc.queryForObject("SELECT status FROM booking WHERE id=?", String.class, id)).isEqualTo("REQUESTED");
        assertThat(count("SELECT COUNT(*) FROM booking_outbox WHERE booking_id=?", id)).isZero();
        assertThat(count("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='ACCEPT'", id)).isZero();
        assertThat(count("SELECT COUNT(*) FROM wallet_reservation WHERE business_key=?", "BOOKING_" + id)).isZero();
    }

    /** 通过独立 JVM 在真实 SEND_OK 之后强制退出，凭据通过本机匿名管道传递。 */
    private void crashAfterSend(BookingOutbox.Task task) throws Exception {
        Path classpath = Files.createTempFile("booking-crash-", ".jar");
        Process child = null;
        try {
            String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            var manifest = new java.util.jar.Manifest();
            manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
            String entries = java.util.Arrays.stream(cp.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator)))
                    .map(entry -> Path.of(entry).toAbsolutePath().toUri().toASCIIString())
                    .collect(java.util.stream.Collectors.joining(" "));
            manifest.getMainAttributes().putValue("Class-Path", entries);
            try (var jar = new java.util.jar.JarOutputStream(Files.newOutputStream(classpath), manifest)) {
                jar.finish();
            }
            String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                    "-Denjoyrent.phase1.crashWorker=true", "-cp", classpath.toString(),
                    "com.enjoyrent.infrastructure.messaging.BookingCrashWorker").redirectErrorStream(true)
                    .redirectOutput(Path.of("legacy", "target", "booking-crash-worker.log").toFile()).start();
            try (var stdin = new OutputStreamWriter(child.getOutputStream(), StandardCharsets.UTF_8)) {
                stdin.write(String.join("\n", database.source().getJdbcUrl(), database.source().getUsername(),
                        database.source().getPassword(),
                        isolatedTopic(), Long.toString(task.bookingId()), Long.toString(task.noticeEventId())) + "\n");
            }
            assertThat(child.waitFor(45, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).as("确认后崩溃的专用退出码，见 legacy/target/booking-crash-worker.log").isEqualTo(73);
        } finally {
            if (child != null && child.isAlive()) {
                child.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
            Files.deleteIfExists(classpath);
        }
    }

    /** 创建具有正式角色记录的虚构账号。 */
    private BusinessActor actor(String role) {
        return new TransactionTemplate(manager).execute(tx -> {
            long id = db.insert("INSERT INTO app_user(username,password_hash) VALUES(?,'fixture')",
                    "test_" + UUID.randomUUID().toString().substring(0, 18));
            jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,?)", id, role);
            return new BusinessActor(id, Set.of("ROLE_" + role));
        });
    }

    /** 建立可预约的独立出租单元及其已审核快照。 */
    private long property(BusinessActor owner) {
        return new TransactionTemplate(manager).execute(tx -> {
            String hash = UUID.randomUUID().toString().replace("-", "") + "0".repeat(32);
            long verified = db.insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'虚构产权人')", hash);
            jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)", owner.userId(), verified);
            long property = db.insert("""
                    INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published)
                    VALUES(?,?,'WHOLE',?,'APPROVED',TRUE)
                    """, owner.userId(), verified, hash);
            long unit = db.insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'WHOLE')", property);
            jdbc.update("""
                    INSERT INTO property_revision(property_id,revision_number,snapshot_json)
                    VALUES(?,1,JSON_OBJECT('input',JSON_OBJECT('title','测试','address','虚构','photoFileIds', JSON_ARRAY()),
                        'units',JSON_ARRAY(JSON_OBJECT('id',?))))
                    """, property, unit);
            return unit;
        });
    }

    /** 从生产预约服务建立未来的看房申请。 */
    private long create(long unit, BusinessActor tenant) {
        return bookings.create(new Create(unit, Instant.now().plus(Duration.ofDays(1)), UUID.randomUUID()), tenant).id();
    }

    /** 读取这笔预约真实生成的接受审计并生成稳定任务 Key。 */
    private BookingOutbox.Task notice(long id) {
        return new BookingOutbox.Task(id, jdbc.queryForObject(
                "SELECT accept_notice_event_id FROM booking_outbox WHERE booking_id=?", Long.class, id));
    }

    /** 按原始租客和事件统计已提交的收件记录。 */
    private int noticeCount(BookingOutbox.Task task) {
        return count("SELECT COUNT(*) FROM notification n JOIN booking b ON n.user_id=b.tenant_user_id "
                + "WHERE n.event_id=? AND b.id=?", task.noticeEventId(), task.bookingId());
    }

    /** 只把真实消费者写下的检查审计视为 Broker 到期送达。 */
    private boolean checked(long booking) {
        return count("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND action='MQ_TIMEOUT_CHECK' AND subject_id=?",
                booking) > 0;
    }

    /** 执行本测试定义的参数化计数查询。 */
    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }
}
