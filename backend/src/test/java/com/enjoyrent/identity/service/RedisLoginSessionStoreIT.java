package com.enjoyrent.identity.service;

import com.enjoyrent.identity.config.JwtProperties;
import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.*;

/**
 * Redis认证组件的集成测试，负责验证刷新原子轮换、并发重用、登录过期和账号限流行为。
 * 连接本机Redis并为每个用例使用独立命名空间，清理自身数据后关闭连接，不启动HTTP后端。
 * 通过-Dtest=RedisLoginSessionStoreIT显式选择运行。
 */
class RedisLoginSessionStoreIT {
    private LettuceConnectionFactory factory;
    private LoginSessionStore store;
    private StringRedisTemplate redis;
    private JwtProperties properties;
    private String sid;

    /**
     * 连接本机测试Redis，为每个用例创建独立命名空间和随机登录标识，避免污染已有认证记录。
     */
    @BeforeEach
    void setup() {
        factory = new LettuceConnectionFactory("127.0.0.1",
                Integer.getInteger("test.redis.port", 16379));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        properties = new JwtProperties("test", "test", "test", Path.of("unused"),
                Duration.ofMinutes(15), Duration.ofDays(7),
                "enjoy-rent:test:" + UUID.randomUUID());
        store = new LoginSessionStore(redis, properties);
        sid = UUID.randomUUID().toString();
    }

    /**
     * 仅扫描并删除本用例命名空间中的键，再关闭Redis连接工厂，不清空其他项目数据。
     */
    @AfterEach
    void cleanup() {
        try (var keys = redis.scan(org.springframework.data.redis.core.ScanOptions.scanOptions()
                .match(properties.redisNamespace() + ":*").count(100).build())) {
            while (keys.hasNext()) redis.delete(keys.next());
        }
        factory.destroy();
    }

    /** 管理员按账号撤销多端登录，其他用户和之后的新登录仍可正常使用。 */
    @Test
    void accountRevocationInvalidatesAllDevicesButNotOtherUsersOrLaterLogins() {
        store.create(sid, 42, "first", Duration.ofMinutes(1));
        store.create("tablet", 42, "second", Duration.ofMinutes(1));
        store.create("other", 43, "third", Duration.ofMinutes(1));
        store.revokeAll(42);
        assertThat(store.active(sid, 42)).isFalse();
        assertThat(store.rotate("tablet", "second", "rotated")).isEmpty();
        assertThat(store.remaining("tablet")).isZero();
        assertThat(store.active("other", 43)).isTrue();
        store.create("later", 42, "again", Duration.ofMinutes(1));
        assertThat(store.active("later", 42)).isTrue();
        assertThat(store.rotate("later", "again", "fresh")).isEqualTo("42");
        store.revokeAll(42);
        assertThat(store.remaining("later")).isZero();
        assertThat(store.active("other", 43)).isTrue();
    }

    /** 验证真实 Lua 刷新轮换不延长 TTL，旧刷新哈希重用会撤销整次登录。 */
    @Test
    void rotationPreservesExpiryAndRejectsReplay() {
        store.create(sid, 42, "old-hash", Duration.ofSeconds(60));
        Duration before = store.remaining(sid);
        assertThat(store.rotate(sid, "old-hash", "new-hash")).isEqualTo("42");
        assertThat(store.remaining(sid)).isLessThanOrEqualTo(before);
        assertThat(store.active(sid, 42)).isTrue();
        assertThat(store.rotate(sid, "old-hash", "attacker-hash")).isEmpty();
        assertThat(store.active(sid, 42)).isFalse();
    }

    /**
     * 并发提交同一刷新凭证，验证最多一个操作成功，另一次重用会使该次登录失效。
     *
     * @throws Exception 并发任务执行失败或等待超时
     */
    @Test
    void onlyOneConcurrentRefreshCanSucceed() throws Exception {
        store.create(sid, 42, "old", Duration.ofMinutes(1));
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<String> first = pool.submit(() -> { start.await(); return store.rotate(sid, "old", "a"); });
            Future<String> second = pool.submit(() -> { start.await(); return store.rotate(sid, "old", "b"); });
            start.countDown();
            var results = java.util.List.of(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS));
            assertThat(results).containsExactlyInAnyOrder("42", "");
            // 第二次重用触发整次登录撤销。
            assertThat(store.active(sid, 42)).isFalse();
        }
    }

    /**
     * 等待短期登录记录真实过期，验证访问状态和刷新轮换都拒绝已过期登录。
     *
     * @throws Exception 等待过期时线程被中断
     */
    @Test
    void revokeAndExpirationDenyAccess() throws Exception {
        store.create(sid, 42, "hash", Duration.ofMillis(50));
        Thread.sleep(100);
        assertThat(store.active(sid, 42)).isFalse();
        assertThat(store.rotate(sid, "hash", "new")).isEmpty();
    }

    /**
     * 验证同来源同账号限流不区分用户名大小写，超限返回429，且不影响尚未超限的其他账号。
     */
    @Test
    void loginLimitSharesCaseInsensitiveAccountAndReturns429() {
        LoginRateLimiter limiter = new LoginRateLimiter(redis, properties);
        for (int attempt = 0; attempt < 10; attempt++) {
            limiter.check("127.0.0.1", attempt % 2 == 0 ? "tenant_demo" : "TENANT_DEMO");
        }
        assertThatThrownBy(() -> limiter.check("127.0.0.1", "tenant_demo"))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        exception -> assertThat(exception.getStatusCode().value()).isEqualTo(429));
        // 其他账号仍可尝试，避免一次账号限流封死整个地址。
        assertThatCode(() -> limiter.check("127.0.0.1", "other_account")).doesNotThrowAnyException();
    }
}
