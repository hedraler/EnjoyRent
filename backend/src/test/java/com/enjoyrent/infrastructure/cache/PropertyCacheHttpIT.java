package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.EnjoyRentApplication;
import com.enjoyrent.catalog.cache.PropertyIdBloom;
import com.enjoyrent.catalog.cache.PropertyPublicLoader;
import com.enjoyrent.catalog.cache.PublicPropertyContent;
import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;

/** 通过真实 HTTP 请求验证公开房源的两级缓存和版本失效，并比较不同读取模式。两节点仅共享隔离数据库、测试密钥和同组 Redis 命名空间。 */
class PropertyCacheHttpIT {
    static final String ROOT = "enjoy-rent:phase1-http:" + UUID.randomUUID() + ":";
    static final String DETAIL = "/api/properties/42";
    static final int WARMUP = 64, SAMPLE = 256, CONCURRENCY = 4;
    @TempDir static Path files;
    static WalletTestDatabase database;

    /** 为集成测试包装数据源，统计 SQL 执行次数并记录事务提交时刻。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        /** 代理当前测试库的连接，保留原有测试库的生命周期管理方式。 */
        @Bean(destroyMethod = "") MeasuredDataSource dataSource() { return new MeasuredDataSource(database.source()); }
    }

    /** 在随机端口启动 Spring 测试节点，隔离缓存键前缀并关闭无关定时任务和默认消息功能。 */
    @SpringBootTest(classes = {EnjoyRentApplication.class, Fixture.class},
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
            "app.booking.jobs-enabled=false", "app.booking.mq-enabled=false",
            "app.coupons.worker-enabled=false", "app.coupons.redis-prefix=${phase1.root}${phase1.group}:coupon:",
            "app.cache.property-bloom.maintenance-enabled=false", "app.infra.host=127.0.0.1",
            "spring.datasource.password=isolated", "server.address=127.0.0.1",
            "app.business-cache.redis-prefix=${phase1.root}${phase1.group}:",
            "app.business-cache.public-miss-limit-enabled=false", "app.business-cache.max-fallback-loads=4",
            "app.business-cache.invalidate-in-direct=true"})
    static abstract class NodeConfig {
        /** 为各节点绑定测试认证命名空间、签名密钥、上传目录和产权加密密钥。 */
        @DynamicPropertySource
        static void resources(DynamicPropertyRegistry env) {
            env.add("phase1.root", () -> ROOT);
            // Sentinel fixtures supply their own group, addressed with a separately verified permit.
            if (System.getProperty("spring.data.redis.sentinel.master") == null
                    && System.getenv("REDIS_SIM_PASSWORD") == null) {
                env.add("spring.data.redis.port", com.enjoyrent.fixture.LocalRedis::port);
            }
            env.add("app.auth.redis-namespace", () -> ROOT + "auth");
            env.add("app.auth.key-directory", files::toString);
            env.add("app.files.storage-root", () -> files.resolve("uploads").toString());
            env.add("app.owner.identity-key-file", () -> files.resolve("owner.key").toString());
        }
    }
    /** 作为双节点测试中的写入端，发起房源上下架操作并触发缓存失效。 */
    @TestPropertySource(properties = {"phase1.group=dual", "phase1.node=A", "app.business-cache.mode=TWO_LEVEL"})
    static class A extends NodeConfig {}
    /** 作为双节点测试中的读取端，利用可观测的加载器控制慢请求回填缓存的时机。 */
    @TestPropertySource(properties = {"phase1.group=dual", "phase1.node=B", "app.business-cache.mode=TWO_LEVEL"})
    static class B extends NodeConfig {
        @MockitoSpyBean(name="property.public") PropertyPublicLoader loader;
    }
    /** 直接从数据库读取房源，为同负载对比提供基准。 */
    @TestPropertySource(properties = {"phase1.group=db", "app.business-cache.mode=DIRECT"})
    static class Db extends NodeConfig {}
    /** 仅启用 Redis 二级缓存，测量远程缓存对读取的影响。 */
    @TestPropertySource(properties = {"phase1.group=redis", "app.business-cache.mode=REDIS"})
    static class L2 extends NodeConfig {}
    /** 同时启用本地一级缓存和 Redis 二级缓存，测量两级缓存的读取表现。 */
    @TestPropertySource(properties = {"phase1.group=both", "app.business-cache.mode=TWO_LEVEL"})
    static class Both extends NodeConfig {}
    /** 在两级缓存之上启用旧版房源编号过滤器，测量对不存在房源的拦截效果。 */
    @TestPropertySource(properties = {"phase1.group=filter", "app.business-cache.mode=TWO_LEVEL", "app.cache.property-bloom.mode=LEGACY"})
    static class Filter extends NodeConfig {}

    /** 封装单个节点独立的应用上下文、HTTP 客户端和缓存测量组件。 */
    static final class Node implements AutoCloseable {
        final TestContext context;
        final BusinessCache cache;
        final MeasuredDataSource sql;
        final PropertyIdBloom bloom;
        final StringRedisTemplate redis;
        final ObjectMapper json;
        final String base;
        final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

        /** 按指定配置获取测试上下文、随机端口、SQL 计数器、缓存和 Redis 客户端。 */
        Node(Class<?> config) {
            context = new TestContextManager(config).getTestContext();
            ApplicationContext app = context.getApplicationContext();
            sql = app.getBean(MeasuredDataSource.class);
            cache = app.getBean(BusinessCache.class);
            bloom = app.getBean(PropertyIdBloom.class);
            redis = app.getBean(StringRedisTemplate.class);
            json = app.getBean(ObjectMapper.class);
            base = "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");
        }
        /** 向本机测试节点发送 HTTP 请求，按需附带登录凭证和 JSON 请求体。 */
        HttpResponse<String> send(String path, String method, Object body, String token) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
            if (token != null) request.header("Authorization", "Bearer " + token);
            if (body != null) request.header("Content-Type", "application/json");
            request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
        /** 核对 HTTP 状态码并提取响应中的业务数据。 */
        JsonNode data(HttpResponse<String> response, int status) {
            assertThat(response.statusCode()).as("HTTP %s %s",response.request().method(),
                    response.request().uri().getPath()).isEqualTo(status);
            return json.readTree(response.body()).path("data");
        }
        /** 匿名查询编号为 42 的样本房源详情。 */
        JsonNode detail() throws Exception { return data(send(DETAIL, "GET", null, null), 200); }
        /** 关闭 HTTP 客户端并将当前节点的测试上下文标记为失效。 */
        @Override public void close() {
            http.close();
            context.markApplicationContextDirty(HierarchyMode.CURRENT_LEVEL);
        }
    }

    /** 准备临时密钥和隔离数据库，验证双节点缓存生命周期，并在相同负载下比较四种读取模式和过滤器行为。 */
    @Test void publicHttpLifecycleAndSameLoadComparison() throws Exception {
        var keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        var pair = keys.generateKeyPair();
        pem("private", pair.getPrivate().getEncoded());
        pem("public", pair.getPublic().getEncoded());
        Files.write(files.resolve("owner.key"), new byte[32]);
        try (var isolated = new WalletTestDatabase("enjoy_rent_schema.sql",
                "migrate_property_id_gate.sql", "create_property_stats_version.sql")) {
            database = isolated;
            try (var a = new Node(A.class)) {
                try {
                    String ownerToken = fixture(a);
                    try (var b = new Node(B.class)) { dual(a, b, ownerToken); }
                    for (Class<?> mode : List.of(Db.class, L2.class, Both.class, Filter.class)) {
                        try (var node = new Node(mode)) { compare(node, mode); }
                    }
                    PropertyBloomHttpComparison.run(a, ownerToken);
                } finally {
                    try (var keysToRemove = a.redis.scan(ScanOptions.scanOptions().match(ROOT + "*").count(200).build())) {
                        while (keysToRemove.hasNext()) a.redis.delete(keysToRemove.next());
                    }
                }
            }
        } finally { database = null; }
    }

    /** 将临时生成的 JWT 密钥按 PEM 格式写入测试目录。 */
    static void pem(String type, byte[] data) throws Exception {
        String tag = type.toUpperCase(Locale.ROOT) + " KEY";
        Files.writeString(files.resolve("jwt-" + type + ".pem"), "-----BEGIN " + tag + "-----\n"
                + Base64.getMimeEncoder().encodeToString(data) + "\n-----END " + tag + "-----\n");
    }

    /** 登录测试房东账号，准备产权、私有文件、公开文件及四套已上架的整租房源，返回登录凭证。 */
    static String fixture(Node a) throws Exception {
        var credentials = Map.of("username", "phase1_owner", "password", "FixtureRent123!");
        long owner = a.data(a.send("/api/auth/register", "POST", credentials, null), 201).path("id").asLong();
        var db = new JdbcTemplate(database.source());
        db.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER')", owner);
        db.update("INSERT INTO verified_owner(id,identity_hash,legal_name) VALUES(1,REPEAT('1',64),'fixture')");
        db.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,1)", owner);
        db.update("""
                INSERT INTO file_object(id,uploader_user_id,storage_key,original_filename,media_type,size_bytes,sha256,visibility,purpose,status)
                VALUES(1,?,'fixture/1','a.png','image/png',10,SHA2('a',256),'PRIVATE','PROPERTY_OWNERSHIP','READY'),
                      (2,?,'fixture/2','b.png','image/png',10,SHA2('b',256),'PUBLIC','PUBLIC_IMAGE','READY')
                """, owner, owner);
        for (long id : List.of(10L, 20L, 30L, 42L)) {
            db.update("""
                    INSERT INTO rental_property(id,owner_user_id,verified_owner_id,rental_mode,address_key,status,published,version,revision_number)
                    VALUES(?,?,1,'WHOLE',SHA2(?,256),'APPROVED',1,17,1)
                    """, id, owner, "fixture" + id);
            db.update("INSERT INTO rental_unit(id,property_id,unit_code) VALUES(?,?,'WHOLE')", id, id);
            var unit = new UnitInput("WHOLE","整套",new BigDecimal("45.00"),180000);
            var input = new Write(RentalMode.WHOLE, "公开房源" + id,"测试市","测试区","测试小区",
                    "private-address-sentinel","公开介绍",1L,List.of(2L),List.of(unit),null);
            var view = new UnitView(id, unit.code(), unit.name(), unit.area(), unit.monthlyRentFen(), null);
            db.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,?)",
                    id, a.json.writeValueAsString(new Snapshot(input,List.of(view))));
        }
        return a.data(a.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
    }

    /** 核对公开响应的隐私保护、两级缓存命中和跨节点上下架传播，验证旧通知不会使版本回退。 */
    static void dual(Node a, Node b, String token) throws Exception {
        until(() -> a.cache.subscriptionReady() && b.cache.subscriptionReady());
        var first = a.detail();
        assertThat(first.path("version").asLong()).isEqualTo(17);
        assertThat(first.path("address").isNull()).isTrue();
        assertThat(first.path("ownershipFileId").isNull()).isTrue();
        assertThat(first.path("province").asText()).isEmpty();
        String key = ROOT + "dual:property.public:42";
        assertThat(a.redis.opsForValue().get(key)).contains("公开房源42").doesNotContain(
                "private-address-sentinel","ownershipFileId","housingApplicationId","history");
        long beforeSql = b.sql.statements.sum();
        assertThat(b.detail()).isEqualTo(first);
        var middle = b.cache.metrics();
        assertThat(middle.get("l2Hits")).isOne();
        assertThat(b.detail()).isEqualTo(first);
        assertThat(b.cache.metrics().get("l1Hits")).isOne();
        assertThat(b.cache.metrics().get("redisCommands")).isEqualTo(middle.get("redisCommands"));
        assertThat(b.sql.statements.sum()).isEqualTo(beforeSql);
        String writePath = "/api/owner/properties/42/publication";
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var aFloor = pool.submit(() -> observeFloor(a, 18));
            var bFloor = pool.submit(() -> observeFloor(b, 18));
            var response = a.send(writePath, "PUT", Map.of("version",17,"published",false), token);
            long success = System.nanoTime();
            a.data(response, 200);
            // GETs start after the caller receives success. First 404 includes scheduling and HTTP round trip.
            var a404 = pool.submit(() -> firstMissing(a));
            var b404 = pool.submit(() -> firstMissing(b));
            long commit = a.sql.publicationCommit.get();
            assertThat(commit).isPositive().isLessThan(success);
            var ma = a404.get();
            var mb = b404.get();
            System.out.printf(Locale.ROOT,
                    "PHASE1_HIDE commit_to_http_ms=%.3f commit_to_floor_A_ms=%.3f B_ms=%.3f http_to_404_A_ms=%.3f B_ms=%.3f stale_A=%d B=%d%n",
                    ms(success-commit), ms(aFloor.get()-commit), ms(bFloor.get()-commit),
                    ms(ma.time-success), ms(mb.time-success), ma.stale, mb.stale);
        }
        a.data(a.send(writePath,"PUT",Map.of("version",18,"published",true),token),200);
        until(() -> b.cache.localVersion("property.public",42) >= 19);
        for (Node node : List.of(a,b)) assertThat(node.detail().path("version").asLong()).isEqualTo(19);
        assertThat(a.redis.convertAndSend(ROOT+"dual:invalidate", "property.public:42:18")).isGreaterThanOrEqualTo(2L);
        // Ordered Pub/Sub delivery: this unrelated sentinel is observed after the delayed v18 message.
        a.redis.convertAndSend(ROOT+"dual:invalidate", "property.public:43:1");
        until(() -> a.cache.localVersion("property.public",43)==1 && b.cache.localVersion("property.public",43)==1);
        for (Node node : List.of(a,b)) assertThat(node.detail().path("version").asLong()).isEqualTo(19);
        slowRead(a, b, token, 10, false);
        slowRead(a, b, token, 20, true);
        interactions(a, b, token);
    }

    /** 跨节点和账号验证点赞、收藏、评论重试及权限控制，检查撤销操作后互动计数是否归零。 */
    static void interactions(Node a, Node b, String owner) throws Exception {
        var credentials = Map.of("username", "phase1_reader", "password", "FixtureRent123!");
        a.data(a.send("/api/auth/register","POST",credentials,null),201);
        String tenant = a.data(a.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
        String social = DETAIL + "/social";
        assertThat(b.data(b.send(social,"GET",null,owner),200).path("likeCount").asLong()).isZero();
        for (int retry=0; retry<2; retry++) {
            var liked = a.data(a.send(DETAIL+"/like","PUT",null,tenant),200);
            assertThat(liked.path("liked").asBoolean()).isTrue();
            assertThat(liked.path("likeCount").asLong()).isOne();
            var saved = a.data(a.send(DETAIL+"/favorite","PUT",null,tenant),200);
            assertThat(saved.path("favoriteCount").asLong()).isOne();
        }
        until(() -> b.cache.localVersion("property.stats",42)==2);
        var ownerView = b.data(b.send(social,"GET",null,owner),200);
        var tenantView = b.data(b.send(social,"GET",null,tenant),200);
        for (var view : List.of(ownerView, tenantView)) {
            assertThat(view.path("likeCount").asLong()).isOne();
            assertThat(view.path("favoriteCount").asLong()).isOne();
        }
        for (String flag : List.of("liked","favorited")) {
            assertThat(ownerView.path(flag).asBoolean()).isFalse();
            assertThat(tenantView.path(flag).asBoolean()).isTrue();
        }
        String comments = DETAIL+"/comments";
        var input = Map.of("body","预约前可以看房吗？","requestId",UUID.randomUUID());
        long id = a.data(a.send(comments,"POST",input,tenant),200).path("id").asLong();
        assertThat(a.data(a.send(comments,"POST",input,tenant),200).path("id").asLong()).isEqualTo(id);
        long reply = b.data(b.send(comments,"POST",Map.of("body","可以","requestId",UUID.randomUUID(),
                "replyToCommentId",id),owner),200).path("id").asLong();
        until(() -> a.cache.localVersion("property.stats",42)==4);
        assertThat(a.data(a.send(social,"GET",null,null),200).path("commentCount").asLong()).isEqualTo(2);
        a.data(a.send(comments+"/"+reply,"DELETE",null,tenant),403);
        for (int retry=0; retry<2; retry++) {
            b.data(b.send(comments+"/"+reply,"DELETE",null,owner),200);
            a.data(a.send(comments+"/"+id,"DELETE",null,tenant),200);
            a.data(a.send(DETAIL+"/like","DELETE",null,tenant),200);
            a.data(a.send(DETAIL+"/favorite","DELETE",null,tenant),200);
        }
        until(() -> b.cache.localVersion("property.stats",42)==8);
        for (Node node : List.of(a,b)) {
            var counts = node.data(node.send(social,"GET",null,tenant),200);
            for (String field : List.of("likeCount","favoriteCount","commentCount"))
                assertThat(counts.path(field).asLong(-1)).isZero();
        }
        System.out.println("PHASE1_SOCIAL nodes=2 actors=2 likes=0 favorites=0 comments=0 statsVersion=8");
    }

    /** 在节点 B 完成真实 MySQL 查询或 Redis 读取后、条件回填前暂停请求，由节点 A 通过房东接口下架房源，验证慢请求返回 404 且不会回填旧版本。 */
    static void slowRead(Node a, Node b, String token, long id, boolean redisHit) throws Exception {
        String path = "/api/properties/" + id;
        String key = ROOT + "dual:property.public:" + id;
        if (redisHit) a.data(a.send(path,"GET",null,null),200);
        PropertyPublicLoader spy = AopTestUtils.getUltimateTargetObject(
                b.context.getApplicationContext().getBean("property.public"));
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        if (redisHit) {
            doAnswer(call -> {
                var result = (VersionedCacheLoader.Snapshot<?>)call.callRealMethod();
                if (result != null && result.value() instanceof PublicPropertyContent item && item.id()==id && result.version()==17)
                    pause(entered, resume);
                return result;
            }).when(spy).decode(anyLong(), any());
        } else {
            doAnswer(call -> {
                VersionedCacheLoader.Snapshot<PublicPropertyContent> entry = call.getArgument(0);
                if (entry.value().id()==id && entry.version()==17) pause(entered, resume);
                return call.callRealMethod();
            }).when(spy).encode(any());
        }
        String ownerPath = "/api/owner/properties/" + id + "/publication";
        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            var late = worker.submit(() -> b.send(path, "GET", null, null));
            try {
                assertThat(entered.await(6, TimeUnit.SECONDS)).isTrue();
                a.data(a.send(ownerPath,"PUT",Map.of("version",17,"published",false),token),200);
                until(() -> b.cache.localVersion("property.public",id)==18);
            } finally { resume.countDown(); }
            b.data(late.get(),404);
        }
        for (Node node : List.of(a,b)) node.data(node.send(path,"GET",null,null),404);
        assertThat(a.redis.opsForValue().get(key)).isNull();
        assertThat(a.redis.opsForValue().get(key+":version")).isEqualTo("18");
        a.data(a.send(ownerPath,"PUT",Map.of("version",18,"published",true),token),200);
        System.out.printf("PHASE1_RACE source=%s property=%d delayed_HTTP=404 Redis_floor=18 data_absent=true%n",
                redisHit ? "Redis" : "MySQL", id);
    }
    /** 通知写入线程读取已到达暂停点，等待对方放行后继续执行。 */
    static void pause(CountDownLatch entered, CountDownLatch resume) throws InterruptedException {
        entered.countDown();
        assertThat(resume.await(9,TimeUnit.SECONDS)).isTrue();
    }

    /** 记录本地缓存版本下界达到预期值时的纳秒时间戳。 */
    static long observeFloor(Node node, long version) throws Exception {
        until(() -> node.cache.localVersion("property.public",42) >= version);
        return System.nanoTime();
    }
    /** 保存首次收到 404 的时刻和此前返回过期数据的 200 响应次数。 */
    record Missing(long time, int stale) {}
    /** 轮询房源详情直至首次收到 404，并统计期间仍返回旧数据的 200 响应次数。 */
    static Missing firstMissing(Node node) throws Exception {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        int stale = 0;
        do {
            int status = node.send(DETAIL,"GET",null,null).statusCode();
            if (status == 404) return new Missing(System.nanoTime(), stale);
            assertThat(status).isEqualTo(200);
            stale++;
        } while (System.nanoTime() < limit);
        throw new AssertionError("HTTP 404 did not converge");
    }
    /** 在十秒内轮询节点状态，超时后报告未满足的条件。 */
    static void until(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("节点未达到预期状态");
            Thread.sleep(1);
        }
    }
    /** 将纳秒耗时换算为毫秒，供测试报告使用。 */
    static double ms(long nanos) { return nanos / 1_000_000d; }

    /** 预热节点后测量 SQL、缓存和布隆过滤器指标的增量，并计算请求延迟的第 95 和第 99 百分位数。 */
    static void compare(Node n, Class<?> mode) throws Exception {
        if (mode != Db.class) until(n.cache::subscriptionReady);
        if (mode == Filter.class) assertThat(n.bloom.reconcile()).isTrue();
        load(n, WARMUP);
        long sql = n.sql.statements.sum();
        var before = n.cache.metrics();
        var bloom = n.bloom.metrics();
        long[] ns = load(n, SAMPLE);
        Arrays.sort(ns);
        var diff = new TreeMap<>(n.cache.metrics());
        diff.replaceAll((key, value) -> value - before.get(key));
        var afterBloom = n.bloom.metrics();
        long excluded = afterBloom.excluded() - bloom.excluded();
        long bypass = afterBloom.bypassed() - bloom.bypassed();
        long reads = afterBloom.redisReads() - bloom.redisReads();
        double bloomMean = reads == 0 ? 0 : ms(afterBloom.membershipNanos() - bloom.membershipNanos()) / reads;
        long statements = n.sql.statements.sum() - sql;
        System.out.printf(Locale.ROOT, "PHASE1_LOAD %s n=%d sql=%d redis=%d bloomReads=%d bloom_mean_ms=%.3f excluded=%d bypass=%d cache=%s p95_ms=%.3f p99_ms=%.3f%n",
                mode.getSimpleName(),SAMPLE,statements,diff.get("redisCommands")+reads,reads,bloomMean,excluded,bypass,diff,
                ms(ns[(int)Math.ceil(.95*SAMPLE)-1]),ms(ns[(int)Math.ceil(.99*SAMPLE)-1]));
        if (mode == Db.class) assertThat(diff.get("redisCommands")).isZero();
        if (mode == Filter.class) {
            assertThat(excluded).isPositive();
            // One remaining author/profile query per social GET on a warm node.
            assertThat(statements).isGreaterThanOrEqualTo(SAMPLE/4L);
        }
    }

    /** 用四个线程按固定比例请求房源详情、互动统计和不存在的房源，核对响应状态和业务结果并记录每次耗时。 */
    static long[] load(Node n, int count) throws Exception {
        long[] timings = new long[count];
        try (var pool = Executors.newFixedThreadPool(CONCURRENCY)) {
            var tasks = new ArrayList<Callable<Void>>();
            for (int i = 0; i < count; i++) {
                int ix = i;
                tasks.add(() -> {
                    int type = ix % 4;
                    long valid = List.of(10L,20L,30L,42L).get((ix / 4) % 4);
                    long id = type == 3 ? valid-1 : valid;
                    String path = "/api/properties/"+id+(type == 2 ? "/social" : "");
                    long start = System.nanoTime();
                    var response = n.send(path, "GET", null, null);
                    timings[ix] = System.nanoTime()-start;
                    JsonNode body = n.data(response,type == 3 ? 404 : 200);
                    if (type < 2) assertThat(body.path("id").asLong()).isEqualTo(valid);
                    if (type == 2) assertThat(body.path("likeCount").asLong(-1)).isZero();
                    return null;
                });
            }
            for (var result : pool.invokeAll(tasks)) result.get();
        }
        return timings;
    }
}
