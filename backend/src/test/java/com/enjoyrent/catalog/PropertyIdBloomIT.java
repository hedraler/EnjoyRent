package com.enjoyrent.catalog;

import com.enjoyrent.catalog.cache.*;
import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.catalog.mapper.PropertyMapper;
import com.enjoyrent.catalog.mapper.PropertyRevisionMapper;
import com.enjoyrent.catalog.mapper.RentalUnitMapper;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.cache.BusinessCache;
import com.enjoyrent.infrastructure.cache.RedisIdBloom;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.owner.mapper.OwnerApplicationMapper;
import com.enjoyrent.owner.service.ReviewAuditService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static java.util.concurrent.TimeUnit.SECONDS;

/** 两个独立节点对象使用不同 Redis 连接。所有建房、提交、审核、上架和读取均调用业务代码。 */
@SpringJUnitConfig(OwnerCatalogPersistenceIT.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PropertyIdBloomIT {
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager tx;
    @Autowired PropertyService properties;
    @Autowired PropertyMapper mapper;
    @Autowired ObjectMapper json;
    @Autowired PropertyIdBloom eventSink;
    @Autowired ApplicationContext context;
    private JdbcTemplate db;
    private final String prefix = "enjoy-rent:test:bloom:" + UUID.randomUUID() + ":";
    private final List<LettuceConnectionFactory> connections = new ArrayList<>();
    private ControlledRedis redisA, redisB;
    private PropertyIdBloom a, b;
    private BusinessActor admin;

    @BeforeEach
    void start() {
        db = new JdbcTemplate(source);
        admin = actor("ADMIN");
        redisA = connect(); redisB = connect();
        a = node(redisA); b = node(redisB);
        // 瘦测试上下文的事件桥：真实事务提交后才会收到 Created；节点 A 是本用例的写节点。
        doAnswer(invocation -> { a.afterCreate(invocation.getArgument(0)); return null; }).when(eventSink).afterCreate(any());
    }

    private ControlledRedis connect() {
        var connection = new LettuceConnectionFactory(System.getProperty("test.redis.host", "127.0.0.1"),
                Integer.getInteger("test.redis.port", 16379));
        connection.afterPropertiesSet();
        connections.add(connection);
        return new ControlledRedis(connection);
    }

    private PropertyIdBloom node(StringRedisTemplate redis) {
        return new PropertyIdBloom(new RedisIdBloom(redis, prefix + "{bf:property}", 64, 3),
                db, tx, PropertyIdBloom.Mode.LEGACY, false, 60000, 1);
    }

    private RedisIdBloom bitmap() { return new RedisIdBloom(redisB, prefix + "{bf:property}", 64, 3); }

    @AfterEach
    void stop() {
        try {
            if (redisA != null) {
                var keys = redisA.keys(prefix + "*");
                if (!keys.isEmpty()) redisA.delete(keys);
            }
        } finally {
            connections.forEach(LettuceConnectionFactory::destroy);
        }
    }

    @Test
    void slowAllocatorFailedBatchAndRestartKeepNewListingsReachable() throws Exception {
        db.execute("ALTER TABLE rental_property AUTO_INCREMENT=10000");
        var first = owner();
        long high = properties.create(first.input(), first.actor()).id();
        assertThat(b.reconcile()).isTrue();
        assertThat(bitmap().plan().confirmedHigh()).isEqualTo(high);
        var slow = owner(); var fast = owner(); var third = owner();
        var allocated = new CompletableFuture<Long>();
        var releaseAllocator = new CountDownLatch(1);
        var scanning = new CountDownLatch(1);
        var releaseScanner = new CountDownLatch(1);
        long thirdId;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                var slowCreate = workers.submit(() -> new TransactionTemplate(tx).execute(s -> {
                    long id = properties.create(slow.input(), slow.actor()).id();
                    allocated.complete(id);
                    await(releaseAllocator);
                    return id;
                }));
                long low = allocated.get(10, SECONDS);
                long candidate = properties.create(fast.input(), fast.actor()).id();
                assertThat(low).isEqualTo(high + 1);
                assertThat(candidate).isEqualTo(high + 2);
                long start = System.nanoTime();
                assertThat(b.reconcile()).isFalse();
                long lockMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                assertThat(b.metrics().lockConflicts()).isEqualTo(1);
                assertThat(bitmap().plan().confirmedHigh()).isEqualTo(high);

                AtomicInteger failedAdds = new AtomicInteger();
                redisA.before = args -> {
                    if ("created".equals(args[0])) {
                        failedAdds.incrementAndGet();
                        throw new DataAccessResourceFailureException("fixture: after-commit Redis unavailable");
                    }
                };
                releaseAllocator.countDown();
                assertThat(slowCreate.get(10, SECONDS)).isEqualTo(low);
                assertThat(failedAdds.get()).isEqualTo(1);
                assertThat(b.definitelyAbsent(low)).isFalse();

                AtomicInteger batches = new AtomicInteger();
                redisB.before = args -> {
                    if ("batch".equals(args[0])) {
                        if (batches.incrementAndGet() == 2) throw new DataAccessResourceFailureException("fixture: lost second batch");
                        scanning.countDown();
                        await(releaseScanner);
                    }
                };
                var scan = workers.submit(b::reconcile);
                await(scanning);
                // 第三位房东在新的扫描快照仍然打开时完成独立创建与上架，补位也故意失败。
                var draft = workers.submit(() -> properties.create(third.input(), third.actor())).get(10, SECONDS);
                thirdId = draft.id();
                assertThat(thirdId).isEqualTo(high + 3);
                publish(draft, third.actor());
                assertColdDetail(b, thirdId, "during-scan:");
                releaseScanner.countDown();
                assertThatThrownBy(() -> scan.get(10, SECONDS)).hasCauseInstanceOf(DataAccessResourceFailureException.class);
                assertThat(bitmap().plan().confirmedHigh()).isEqualTo(high);
                redisB.before = args -> {};
                var restarted = node(redisB);
                assertThat(restarted.definitelyAbsent(thirdId)).isFalse();
                assertColdDetail(restarted, thirdId, "after-restart:");
                publish(properties.detail(low, slow.actor(), false), slow.actor());
                assertColdDetail(restarted, low, "published-after-restart:");
                assertThat(restarted.reconcile()).isTrue();
                assertThat(bitmap().plan().confirmedHigh()).isEqualTo(thirdId);
                for (long id : List.of(low, candidate, thirdId))
                    assertThat(bitmap().check(id)).isEqualTo(RedisIdBloom.Decision.POSSIBLE);
                System.out.printf("BLOOM_ONLINE high=%d slow=%d earlyCommit=%d lockConflictMs=%d scanConcurrent=%d failedBatchH=%d restartedH=%d publishedRead=%d%n",
                        high, low, candidate, lockMs, thirdId, high, bitmap().plan().confirmedHigh(), thirdId);
            } finally {
                releaseAllocator.countDown();
                releaseScanner.countDown();
            }
        }
    }

    @Test
    void creationContinuesDuringInitialBuildAndGenerationReplacement() throws Exception {
        var seed = owner();
        long previousId = properties.create(seed.input(), seed.actor()).id();
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            for (boolean rebuilding : List.of(false, true)) {
                var original = bitmap().plan();
                assertThat(original.healthy()).isEqualTo(rebuilding);
                var scanning = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                redisB.before = args -> {
                    if ("batch".equals(args[0])) { scanning.countDown(); await(release); }
                };
                var build = worker.submit(b::rebuild);
                long created;
                try {
                    await(scanning);
                    var owner = owner();
                    created = properties.create(owner.input(), owner.actor()).id();
                    assertThat(created).isGreaterThan(previousId);
                    assertThat(bitmap().plan()).isEqualTo(original);
                    assertThat(a.definitelyAbsent(created)).isFalse();
                } finally {
                    release.countDown();
                }
                assertThat(build.get(10, SECONDS)).isTrue();
                var published = bitmap().plan();
                assertThat(published.generation()).isNotEqualTo(original.generation());
                assertThat(published.confirmedHigh()).isEqualTo(previousId);
                assertThat(bitmap().check(created)).isEqualTo(RedisIdBloom.Decision.OUTSIDE);
                System.out.printf("BLOOM_BUILD rebuilding=%s scannedThrough=%d concurrentlyCreated=%d%n", rebuilding, previousId, created);
                previousId = created;
            }
        }
    }

    @Test
    void lostBitmapMalformedGenerationAndOldImportCannotPublishAnIncompleteRange() {
        var owner = owner();
        long id = properties.create(owner.input(), owner.actor()).id();
        assertThat(a.reconcile()).isTrue();
        var bitmap = bitmap();
        var old = bitmap.plan();
        var staging = bitmap.prepare(old);
        assertThat(bitmap.batch(old, staging, List.of(id))).isTrue();
        String epoch = bitmap.pauseForImport();
        assertThatThrownBy(bitmap::pauseForImport).isInstanceOf(IllegalStateException.class);
        assertThat(bitmap.publish(old, staging, id)).isFalse();
        assertThat(bitmap.check(id)).isEqualTo(RedisIdBloom.Decision.PAUSED);
        assertThat(bitmap.resumeAfterImport(UUID.randomUUID().toString())).isFalse();
        assertThat(bitmap.resumeAfterImport(epoch)).isTrue();
        assertThat(bitmap.check(id)).isEqualTo(RedisIdBloom.Decision.UNREADY);
        assertThat(b.reconcile()).isTrue();
        assertThat(bitmap.check(id)).isEqualTo(RedisIdBloom.Decision.POSSIBLE);
        redisA.delete(prefix + "{bf:property}:live");
        bitmap.created(id);
        assertThat(redisA.hasKey(prefix + "{bf:property}:live")).isFalse();
        assertThat(a.definitelyAbsent(id)).isFalse();
        assertThat(b.reconcile()).isTrue();
        assertThat(bitmap.check(id)).isEqualTo(RedisIdBloom.Decision.POSSIBLE);
        var committed = bitmap.plan();
        assertThat(a.rebuild()).isTrue();
        assertThat(bitmap.plan().generation()).isNotEqualTo(committed.generation());
        assertThat(bitmap.publish(committed, committed.generation(), id)).isFalse();
        redisA.opsForValue().set(prefix + "{bf:property}:live", "wrong-generation", 0);
        assertThat(bitmap.check(id)).isEqualTo(RedisIdBloom.Decision.UNREADY);
        assertThat(a.reconcile()).isTrue();
        var allocate = new TransactionTemplate(tx);
        var another = owner();
        long rollback = allocate.execute(s -> {
            long rolled = properties.create(another.input(), another.actor()).id();
            s.setRollbackOnly();
            return rolled;
        });
        verify(eventSink, never()).afterCreate(new PropertyIdBloom.Created(rollback));
    }

    @Test
    void coveredMissUsesNoSourceOrVersionSqlAndRealHashCollisionFallsThroughTo404() {
        db.execute("ALTER TABLE rental_property AUTO_INCREMENT=10000");
        var owner = owner();
        long id = properties.create(owner.input(), owner.actor()).id();
        var tiny = new PropertyIdBloom(new RedisIdBloom(redisA, prefix + "{bf:property}", 8, 1),
                db, tx, PropertyIdBloom.Mode.LEGACY, false, 60000, 1);
        assertThat(tiny.rebuild()).isTrue();
        var bitmap = new RedisIdBloom(redisB, prefix + "{bf:property}", 8, 1);
        long excluded = 0, collision = 0;
        for (long gap = 1; gap < id && (excluded == 0 || collision == 0); gap++) {
            if (db.queryForObject("SELECT COUNT(*) FROM rental_property WHERE id=?", Long.class, gap) != 0) continue;
            if (bitmap.check(gap) == RedisIdBloom.Decision.ABSENT) excluded = gap;
            else collision = gap;
        }
        assertThat(excluded).isPositive(); assertThat(collision).isPositive();
        long absent = excluded, falsePositive = collision;
        var loader = spy(new PropertyPublicLoader(mapper, tiny, json));
        try (var cache = new BusinessCache(Map.of(), Map.of(PropertyCacheKeys.PUBLIC, loader), redisA,
                prefix, 4, BusinessCache.Mode.TWO_LEVEL)) {
            var reader = reader(cache);
            expect404(() -> reader.publicDetail(absent));
            verify(loader, never()).currentVersion(absent);
            verify(loader, never()).load(absent);
            expect404(() -> reader.publicDetail(falsePositive));
            verify(loader).currentVersion(falsePositive);
            assertThat(tiny.metrics().excluded()).isEqualTo(1);
            assertThat(tiny.metrics().membershipNanos()).isPositive();
            System.out.printf("BLOOM_MISS high=%d excluded=%d versionQueries=0 sourceQueries=0 realCollision=%d status=404%n",
                    id, absent, falsePositive);
        }
    }

    private PropertyService reader(BusinessCache cache) {
        return new PropertyService(context, mapper, context.getBean(PropertyRevisionMapper.class),
                context.getBean(RentalUnitMapper.class), context.getBean(OwnerApplicationMapper.class),
                context.getBean(FileReferenceValidator.class), context.getBean(ReviewAuditService.class), json, cache);
    }

    private void assertColdDetail(PropertyIdBloom node, long id, String namespace) {
        var loader = new PropertyPublicLoader(mapper, node, json);
        try (var cache = new BusinessCache(Map.of(), Map.of(PropertyCacheKeys.PUBLIC, loader), redisB,
                prefix + namespace, 4, BusinessCache.Mode.TWO_LEVEL)) {
            assertThat(reader(cache).publicDetail(id).id()).isEqualTo(id);
        }
    }

    private void publish(View draft, BusinessActor owner) {
        var submitted = properties.submit(draft.id(), new Version(draft.version()), owner);
        var approved = properties.review(draft.id(), new Review(submitted.version(), true, "隔离测试审核"), admin);
        properties.publish(draft.id(), new Publication(approved.version(), true), owner);
    }

    private record Owner(BusinessActor actor, Write input) {}

    private Owner owner() {
        var owner = actor("OWNER");
        long uid = owner.userId();
        String hash = String.format("%064x", uid);
        String address = "虚构住房 " + uid;
        db.update("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'测试房东')", hash);
        db.update("INSERT INTO owner_profile(user_id,verified_owner_id) SELECT ?,id FROM verified_owner WHERE identity_hash=?", uid, hash);
        long proof = file(uid, "PROPERTY_OWNERSHIP", "PRIVATE");
        long photo = file(uid, "PUBLIC_IMAGE", "PUBLIC");
        db.update("""
                INSERT INTO owner_housing_application(applicant_user_id,request_id,legal_name,certificate_file_ids_json,
                certificate_number,property_location,status,reviewer_user_id,reviewed_at)
                VALUES(?,UUID(),'测试房东',JSON_ARRAY(?),'测试证号',?,'APPROVED',?,UTC_TIMESTAMP(3))
                """, uid, proof, address, admin.userId());
        return new Owner(owner, new Write(RentalMode.WHOLE, "隔离库测试房源", "测试市", "测试区", "测试小区", address,
                "测试房源说明", proof, List.of(photo), List.of(new UnitInput("WHOLE", "整套", BigDecimal.TEN, 100000L))));
    }

    private BusinessActor actor(String role) {
        String name = "bf_" + UUID.randomUUID().toString().substring(0, 20);
        db.update("INSERT INTO app_user(username,password_hash,enabled) VALUES(?,'test',TRUE)", name);
        return new BusinessActor(db.queryForObject("SELECT id FROM app_user WHERE username=?", Long.class, name), Set.of("ROLE_" + role));
    }

    private long file(long owner, String purpose, String visibility) {
        String key = UUID.randomUUID().toString();
        db.update("""
                INSERT INTO file_object(uploader_user_id, storage_key, original_filename, media_type, size_bytes,
                sha256, visibility, purpose, status) VALUES(?,?,'fixture.jpg','image/jpeg',10,?,?,?,'READY')
                """, owner, key, "0".repeat(64), visibility, purpose);
        return db.queryForObject("SELECT id FROM file_object WHERE storage_key=?", Long.class, key);
    }

    private static void expect404(Runnable work) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    private static void await(CountDownLatch latch) {
        try { assertThat(latch.await(20, SECONDS)).as("bounded concurrency barrier").isTrue(); }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }

    /** 只在指定位置阻塞或丢失命令。未拦截的所有命令均发送给真实 Redis。 */
    static class ControlledRedis extends StringRedisTemplate {
        volatile Consumer<Object[]> before = args -> {};
        ControlledRedis(LettuceConnectionFactory factory) { super(factory); }
        @Override public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            if (keys.getFirst().endsWith("{bf:property}:meta")) before.accept(args);
            return super.execute(script, keys, args);
        }
    }
}
