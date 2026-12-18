package com.enjoyrent.identity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.enjoyrent.wallet.WalletTestDatabase;
import javax.sql.DataSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

/**
 * 账号认证的真实HTTP集成测试，负责验证注册、登录、刷新、退出以及退出后凭证失效的完整流程。
 * 连接本机MySQL和Redis，使用随机账号及独立Redis命名空间，并仅清理本测试创建的数据。
 * 测试后端使用随机本机端口，随测试上下文关闭。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AuthLiveIT.Database.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class AuthLiveIT {
    private static final String NAMESPACE = "enjoy-rent:test:" + UUID.randomUUID();
    @Value("${local.server.port}") int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @TempDir static Path files;

    /** 为认证接口测试配置独立数据库，避免注册和会话验证影响开发账号。 */
    @TestConfiguration(proxyBeanMethods=false)
    static class Database {
        /** 加载完整数据库结构，随认证测试上下文关闭而回收临时库。 */
        @Bean(destroyMethod="close") WalletTestDatabase isolatedDatabase() throws Exception {
            return new WalletTestDatabase("enjoy_rent_schema.sql");
        }
        /** 让认证服务使用临时库的连接池，关闭操作交给数据库持有者。 */
        @Bean(destroyMethod="") DataSource dataSource(WalletTestDatabase database) { return database.source(); }
    }

    /**
     * 为真实联调注册隔离的Redis命名空间和本机数据库配置；凭据只在测试进程内使用，不输出到日志。
     *
     * @param registry 测试上下文的动态配置注册器
     * @throws Exception 本地环境文件读取失败
     */
    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        IsolatedHttpEnvironment.configure(registry, files, NAMESPACE);
        registry.add("app.booking.mq-enabled", () -> false);
    }

    /** 单机测试直连的基础设施健康检查仍须返回三个独立状态，且不泄露任何连接或授权详情。 */
    @Test
    void reportsSessionReadinessAlongsideDatabaseAndRedis() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            var response = send(client, "GET", "/actuator/health/infra", null, null);
            assertThat(response.statusCode()).isEqualTo(200);
            var health = json.readTree(response.body());
            assertThat(health.path("status").asString()).isEqualTo("UP");
            for (String name : List.of("db", "redis", "cachePermit")) {
                var component = health.path("components").path(name);
                assertThat(component.propertyNames()).as(name).containsExactly("status");
                assertThat(component.path("status").asString()).isEqualTo("UP");
            }
        }
    }

    /**
     * 通过真实HTTP、MySQL和Redis验收注册、登录、刷新和退出闭环，并清理本测试随机创建的数据。
     *
     * @throws Exception HTTP调用、数据访问或资源清理失败
     */
    @Test
    void realRegistrationLoginRefreshAndLogout() throws Exception {
        String username = "jwt_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String credentials = json.writeValueAsString(Map.of("username", username, "password", UUID.randomUUID()+"#X8"));
        // 不配置Cookie管理器，整个认证链路必须只依赖请求头和JSON。
        try (HttpClient client = HttpClient.newHttpClient()) {
            var registration = send(client, "POST", "/api/auth/register", credentials, null);
            assertThat(registration.statusCode()).isEqualTo(201);
            long userId = json.readTree(registration.body()).path("data").path("id").asLong();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role='TENANT'",
                    Integer.class, userId)).isEqualTo(1);
            assertThat(send(client, "POST", "/api/auth/register", credentials, null).statusCode())
                    .isEqualTo(409);
            var login = send(client, "POST", "/api/auth/login", credentials, null);
            assertThat(login.statusCode()).isEqualTo(200);
            assertThat(login.headers().allValues("Set-Cookie")).isEmpty();
            String access = json.readTree(login.body()).path("data").path("accessToken").asText();
            String originalRefresh = json.readTree(login.body()).path("data").path("refreshToken").asText();
            assertThat(originalRefresh).isNotBlank();
            assertThat(send(client, "GET", "/api/me", null, access).statusCode()).isEqualTo(200);
            assertThat(send(client, "GET", "/api/me", null, null).statusCode()).isEqualTo(401);

            var refresh = send(client, "POST", "/api/auth/refresh", tokenBody(originalRefresh), null);
            assertThat(refresh.statusCode()).isEqualTo(200);
            assertThat(refresh.headers().allValues("Set-Cookie")).isEmpty();
            String replacement = json.readTree(refresh.body()).path("data").path("accessToken").asText();
            String replacementRefresh = json.readTree(refresh.body()).path("data").path("refreshToken").asText();
            assertThat(replacement).isNotEqualTo(access);
            assertThat(replacementRefresh).isNotEqualTo(originalRefresh);
            assertThat(send(client, "GET", "/api/me", null, replacement).statusCode()).isEqualTo(200);
            String logoutBody = tokenBody(replacementRefresh);
            var logout = send(client, "POST", "/api/auth/logout", logoutBody, null);
            assertThat(logout.statusCode()).isEqualTo(200);
            assertThat(logout.headers().allValues("Set-Cookie")).isEmpty();
            assertThat(send(client, "POST", "/api/auth/logout", logoutBody, null).statusCode()).isEqualTo(200);
            assertThat(send(client, "GET", "/api/me", null, access).statusCode()).isEqualTo(401);
            assertThat(send(client, "GET", "/api/me", null, replacement).statusCode()).isEqualTo(401);
            assertThat(send(client, "POST", "/api/auth/refresh", tokenBody(replacementRefresh), null).statusCode())
                    .isEqualTo(401);
        } finally {
            // 随机库由测试上下文销毁，绝不按用户名从业务库删除数据。
            try (var keys = redis.scan(ScanOptions.scanOptions().match(NAMESPACE + ":*").count(100).build())) {
                while (keys.hasNext()) redis.delete(keys.next());
            }
        }
    }

    /**
     * 向测试随机端口发送HTTP请求，按需添加JSON类型和Bearer访问凭证，不使用Cookie或CSRF。
     *
     * @param client 当前测试使用的HTTP客户端
     * @param method HTTP方法
     * @param path 目标API路径
     * @param body JSON请求体，为null时不发送请求体
     * @param access 访问Token，为null时不添加Authorization
     * @return 服务端原始HTTP响应
     * @throws Exception 请求构造或网络调用失败
     */
    private HttpResponse<String> send(HttpClient client, String method, String path, String body,
            String access) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (body != null) request.header("Content-Type", "application/json");
        if (access != null) request.header("Authorization", "Bearer " + access);
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 将刷新凭证封装成刷新和退出接口约定的JSON请求体。
     *
     * @param refresh 待显式提交的刷新凭证
     * @return 包含refreshToken字段的JSON字符串
     */
    private String tokenBody(String refresh) {
        return json.writeValueAsString(Map.of("refreshToken", refresh));
    }
}
