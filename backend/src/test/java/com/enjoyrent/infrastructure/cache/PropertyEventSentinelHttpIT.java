package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.catalog.cache.PropertyCreatedDelivery;
import com.enjoyrent.catalog.cache.PropertyIdBloom;
import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.messaging.RocketMqClients;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 验证房源创建事务与异步布隆过滤器更新的衔接。让两个 HTTP 节点分别经历发送中断与许可缺失，检查重投、回源和事件去重。 */
class PropertyEventSentinelHttpIT {
    @TempDir Path work;
    static IsolatedPropertyTopic broker;
    /** 配置共享两级缓存和哨兵组，启用房源事件及布隆过滤器判否，关闭预热以便独立统计实际读取。 */
    @ActiveProfiles("demo")
    @TestPropertySource(properties = {"phase1.group=events", "app.business-cache.mode=TWO_LEVEL", "app.cache.property-bloom.mode=ENFORCE",
            "app.business-cache.max-fallback-loads=2", "app.business-cache.warmup-enabled=false",
            "app.cache.property-events.enabled=true", "spring.data.redis.sentinel.master=enjoy-cache"})
    abstract static class Config extends NodeConfig {
        /** 将哨兵连接信息和房源消息的主题、消费组、NameServer 绑定到本轮测试环境。 */
        @DynamicPropertySource static void eventSettings(DynamicPropertyRegistry r) {
            r.add("spring.data.redis.sentinel.nodes", () -> Objects.requireNonNull(System.getProperty("property.it.sentinels")));
            String password = System.getenv("REDIS_SIM_PASSWORD");
            if (password != null) {
                r.add("spring.data.redis.password", () -> password);
                r.add("spring.data.redis.sentinel.password", () -> password);
            }
            r.add("app.cache.property-events.topic", () -> broker.topic);
            r.add("app.cache.property-events.group", () -> broker.group);
            r.add("app.booking.group-prefix", () -> broker.topic);
            r.add("app.booking.namesrv", () -> broker.namesrv);
        }
    }
    /** 使用有效主节点许可的写入节点，以离线发送端模拟事件积压，并允许测试跳过本地快速更新。 */
    @TestPropertySource(properties="app.cache.topology.manifest=${property.it.permit}")
    static class Writer extends Config {
        @MockitoBean RocketMqClients offlineSender;
        @MockitoSpyBean PropertyIdBloom bloom;
    }
    /** 独立读取节点，跟踪布隆过滤器确认新房源的次数，验证缺少许可时的处理和恢复。 */
    static class Reader extends Config {
        @MockitoSpyBean PropertyIdBloom bloom;
        /** 为读取节点单独指定许可文件，允许在节点运行期间补发许可。 */
        @DynamicPropertySource static void grant(DynamicPropertyRegistry r) {
            r.add("app.cache.topology.manifest", () -> files.resolve("reader-grant").toString());
        }
    }

    /** 使用临时数据库和主题创建积压的房源事件，再启动读取节点核对重投与过滤器更新。 */
    @Test void durableCreationAndRedeliveryOnTwoHttpNodes() throws Exception {
        files = work;
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        pem("private", pair.getPrivate().getEncoded());
        pem("public", pair.getPublic().getEncoded());
        Files.write(files.resolve("owner.key"), new byte[32]);
        try (var isolated = new WalletTestDatabase("enjoy_rent_schema.sql", "migrate_property_id_gate.sql");
             var topic = new IsolatedPropertyTopic()) {
            database = isolated;
            broker = topic;
            try (var a = new Node(Writer.class)) {
                try {
                    String token = fixture(a);
                    var db = new JdbcTemplate(database.source());
                    long id = createDuringBacklog(a, db, token);
                    try (var b = new Node(Reader.class)) { consumeAndReplay(a, b, db, id); }
                } finally {
                    try (var keysToRemove = a.redis.scan(ScanOptions.scanOptions().match(ROOT + "*").count(100).build())) {
                        while (keysToRemove.hasNext()) a.redis.delete(keysToRemove.next());
                    }
                }
            }
        } finally { database = null; broker = null; }
    }

    /** 让发件箱写入失败以核对房源和产权绑定一同回滚，再成功创建并上架，检查事件仍待投递时新房源可读。 */
    private long createDuringBacklog(Node a, JdbcTemplate db, String token) throws Exception {
        assertThat(a.bloom.reconcile()).as("publish initial generation").isTrue();
        long before = a.sql.statements.sum();
        long excluded = a.bloom.metrics().excluded();
        a.data(a.send("/api/properties/41","GET",null,null),404);
        assertThat(a.bloom.metrics().excluded()).isEqualTo(excluded + 1);
        assertThat(a.sql.statements.sum() - before).as("covered hole SQL").isZero();
        doNothing().when(a.bloom).afterCreate(any()); // Drop only the fast local callback.

        long owner = db.queryForObject("SELECT user_id FROM owner_profile WHERE verified_owner_id=1", Long.class);
        db.update("INSERT INTO app_user(username,password_hash,enabled) VALUES('event_reviewer','fixture',TRUE)");
        long admin = db.queryForObject("SELECT id FROM app_user WHERE username='event_reviewer'", Long.class);
        String address = "隔离住房七号";
        db.update("""
                INSERT INTO owner_housing_application(applicant_user_id,request_id,legal_name,certificate_file_ids_json,
                    certificate_number,property_location,status,reviewer_user_id,reviewed_at)
                VALUES(?,UUID(),'测试',JSON_ARRAY(1),'七号',?,'APPROVED',?,UTC_TIMESTAMP(3))
                """, owner, address, admin);
        var input = new Write(RentalMode.WHOLE, "消息补录测试房源", "测试市", "测试区", "测试小区", address,
                "公开房源", 1L, List.of(2L), List.of(new UnitInput("WHOLE", "整套", BigDecimal.TEN, 100000L)));
        db.execute("CREATE TRIGGER fail_event BEFORE INSERT ON domain_event_outbox FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated outbox failure'");
        try {
            assertThat(a.send("/api/owner/properties","POST",input,token).statusCode()).isGreaterThanOrEqualTo(500);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM rental_property", Long.class)).isEqualTo(4);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM domain_event_outbox", Long.class)).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM owner_housing_application WHERE rental_property_id IS NOT NULL", Long.class)).isZero();
        } finally { db.execute("DROP TRIGGER fail_event"); }
        var created = a.data(a.send("/api/owner/properties","POST",input,token),201);
        long id = created.path("id").asLong();
        assertThat(id).isGreaterThan(42);
        assertThat(status(db,id)).isEqualTo("PENDING");
        var app = a.context.getApplicationContext();
        var service = app.getBean(PropertyService.class);
        var actor = new BusinessActor(owner, Set.of("ROLE_OWNER"));
        var submitted = service.submit(id, new Version(created.path("version").asLong()), actor);
        var approved = service.review(id, new Review(submitted.version(), true, "审核通过"), new BusinessActor(admin,Set.of("ROLE_ADMIN")));
        service.publish(id, new Publication(approved.version(), true), actor);
        assertThat(a.data(a.send("/api/properties/"+id,"GET",null,null),200).path("id").asLong()).isEqualTo(id);
        assertThat(a.bloom.metrics().outside()).isPositive();
        System.out.printf("PROPERTY_EVENT rollback=true covered_hole_sql=0 H=42 id=%d backlog_http=200 durable_status=PENDING%n",id);
        return id;
    }

    /** 核对缺少许可时只回源、不确认，授权后重投可处理且发件箱只有一行，同时拒绝内容被改动的事件。 */
    private void consumeAndReplay(Node a, Node b, JdbcTemplate db, long id) throws Exception {
        var accepted = new AtomicInteger();
        doAnswer(call -> {
            boolean result = (boolean)call.callRealMethod();
            if (result) accepted.incrementAndGet();
            return result;
        }).when(b.bloom).confirmCreated(id);
        await(() -> "SENT".equals(status(db,id)), Duration.ofSeconds(45));
        verify(b.bloom, timeout(45000).atLeastOnce()).confirmCreated(id);
        assertThat(accepted.get()).as("missing permit prevents acknowledgement").isZero();
        assertThat(b.data(b.send("/api/properties/"+id,"GET",null,null),200).path("id").asLong()).isEqualTo(id);
        Files.copy(Path.of(System.getProperty("property.it.permit")),files.resolve("reader-grant"));
        await(() -> accepted.get() >= 1, Duration.ofSeconds(65));
        var delivery = b.context.getApplicationContext().getBean(PropertyCreatedDelivery.class);
        int beforeReplay = accepted.get();
        assertThat(delivery.replay(id)).isTrue();
        await(() -> accepted.get() > beforeReplay, Duration.ofSeconds(40));
        var route = b.context.getApplicationContext().getBean("propertyCreatedSubscription", RocketSubscription.class);
        String key = "PROPERTY_CREATED_" + id;
        var modified = Map.of("eventType","PropertyCreated","eventId",key,"schemaVersion",1,
                "propertyId",id,"occurredAt","2000-01-01T00:00:00Z");
        assertThatThrownBy(() -> route.handler().receive(key, b.json.writeValueAsBytes(modified)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(status(db,id)).isEqualTo("SENT");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM domain_event_outbox WHERE aggregate_id=?",Long.class,id)).isOne();
        assertThat(a.bloom.reconcile()).isTrue();
        assertThat(b.bloom.definitelyAbsent(id)).isFalse();
        System.out.printf("PROPERTY_EVENT nodes=2 missing_grant_http=200 missing_grant_ack=0 broker_confirmations=%d outbox_rows=1%n",accepted.get());
    }

    /** 按本次房源编号读取发件箱中唯一创建事件的投递状态。 */
    private static String status(JdbcTemplate db, long id) {
        return db.queryForObject("SELECT status FROM domain_event_outbox WHERE aggregate_id=?",String.class,id);
    }
    /** 在给定期限内轮询事件投递或消费条件，超时即报告未完成的房源事件。 */
    private static void await(BooleanSupplier condition, Duration limit) throws Exception {
        long deadline = System.nanoTime() + limit.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("Timed out waiting for property event");
            Thread.sleep(100);
        }
    }
}
