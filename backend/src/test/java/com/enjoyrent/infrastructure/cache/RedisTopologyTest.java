package com.enjoyrent.infrastructure.cache;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import static org.assertj.core.api.Assertions.assertThat;

/** 用实际的 Spring Boot 配置加载器验证开发、生产和测试连接方式，无需访问外部 Redis。 */
class RedisTopologyTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> {
                context.getEnvironment().getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                new ConfigDataApplicationContextInitializer().initialize(context);
            })
            .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
            .withBean(CacheMasterFence.class);

    /** 模拟发布包的资源范围，排除测试类路径附加的 application.properties。 */
    private ApplicationContextRunner application() {
        return runner.withPropertyValues("spring.config.location=classpath:/application.yml",
                "CACHE_MASTER_PERMIT_FILE=isolated-test.properties");
    }

    /** 本地无须激活 profile，且已有开发密码仍然同时用于数据节点和哨兵。 */
    @Test
    void defaultUsesSentinels() {
        application().withPropertyValues("app.infra.host=127.0.0.1", "REDIS_SIM_PASSWORD=fixture")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var redis = context.getBean(DataRedisProperties.class);
                    assertThat(CacheRedisConfiguration.addresses(redis)).containsExactly(
                            "127.0.0.1:27379", "127.0.0.1:27380", "127.0.0.1:27381");
                    assertThat(redis.getSentinel().getMaster()).isEqualTo("enjoy-cache");
                    assertThat(redis.getSentinel().getPassword()).isEqualTo("fixture");
                    assertThat(redis.getPassword()).isEqualTo("fixture");
                    assertThat(context.getBean(LettuceConnectionFactory.class).isRedisSentinelAware()).isTrue();
                    assertThat(context.getBean(CacheMasterFence.class).managed()).isTrue();
                });
    }

    /** 生产使用部署侧的节点、主节点组和凭据，即便同时启用了 test 也不能直连。 */
    @Test
    void prodUsesDeploymentSettings() {
        for (String profiles : new String[] {"prod", "prod,test"}) {
            application().withPropertyValues("spring.profiles.active=" + profiles,
                    "REDIS_SENTINEL_NODES=one:26379,two:26379,three:26379",
                    "REDIS_SENTINEL_MASTER=production", "REDIS_DATABASE=2",
                    "REDIS_PASSWORD=data-secret", "REDIS_SENTINEL_PASSWORD=observer-secret")
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        var redis = context.getBean(DataRedisProperties.class);
                        assertThat(CacheRedisConfiguration.addresses(redis)).containsExactly(
                                "one:26379", "two:26379", "three:26379");
                        assertThat(redis.getSentinel().getMaster()).isEqualTo("production");
                        assertThat(redis.getSentinel().getPassword()).isEqualTo("observer-secret");
                        assertThat(redis.getPassword()).isEqualTo("data-secret");
                        assertThat(redis.getDatabase()).isEqualTo(2);
                        assertThat(context.getBean(LettuceConnectionFactory.class).isRedisSentinelAware()).isTrue();
                        assertThat(context.getBean(CacheMasterFence.class).managed()).isTrue();
                    });
        }
    }

    /** 缺少生产节点、重复节点或未指定许可路径时拒绝带病启动。 */
    @Test
    void missingOrAmbiguousTopologyFailsClosed() {
        application().withPropertyValues("spring.profiles.active=prod")
                .run(context -> assertThat(context).hasFailed());
        application().withPropertyValues("REDIS_SENTINEL_NODES=one:1,one:1,two:2")
                .run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "REDIS_SENTINEL_NODES 需要三个不同的哨兵地址 host:port"));
        application().withPropertyValues("CACHE_MASTER_PERMIT_FILE=")
                .run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
                        "请通过 CACHE_MASTER_PERMIT_FILE 指定 Redis 主节点许可文件"));
    }

    /** 普通测试与 demo 测试均使用测试资源中的单机连接，不继承哨兵或开发密码。 */
    @Test
    void testClasspathIsStandalone() {
        runner.withPropertyValues("spring.profiles.active=demo", "app.infra.host=127.0.0.1",
                "REDIS_TEST_PORT=16379", "REDIS_SIM_PASSWORD=unused").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getActiveProfiles()).contains("test", "demo");
            var factory = context.getBean(LettuceConnectionFactory.class);
            assertThat(factory.isRedisSentinelAware()).isFalse();
            assertThat(factory.getPort()).isEqualTo(16379);
            assertThat(context.getBean(DataRedisProperties.class).getPassword()).isNull();
            assertThat(context.getBean(CacheMasterFence.class).managed()).isFalse();
        });
    }

    @Test
    void unconfiguredTestHasNoLiveRedisEndpoint() {
        runner.withPropertyValues("spring.profiles.active=demo", "app.infra.host=127.0.0.1")
                .run(context -> assertThat(context.getBean(LettuceConnectionFactory.class).getPort()).isZero());
    }
}
