package com.enjoyrent.infrastructure.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 使用隔离的哨兵集群核对两种客户端。只读演练脚本写入的唯一标记，无需 MySQL 和 RocketMQ。 */
@EnabledIfSystemProperty(named = "test.sentinel.state", matches = ".+")
class RedisTopologyIT {
    /** 分别加载默认和生产配置，通过 Lettuce 与 Redisson 查找同一组哨兵指向的主节点。 */
    @Test
    void bothClientsDiscoverTheIsolatedMaster() throws Exception {
        var inventory = Path.of(System.getProperty("test.sentinel.state")).toFile();
        var state = JsonMapper.builder().build().readTree(inventory);
        String host = state.path("host").asText();
        String nodes = state.path("sentinels").valueStream().map(n -> host + ":" + n.asInt())
                .collect(Collectors.joining(","));
        String expected = state.path("run").asText();
        assertThat(expected).matches("[0-9a-f]{32}");
        var runner = new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(DataRedisAutoConfiguration.class))
                .withUserConfiguration(CacheRedisConfiguration.class)
                .withBean(CacheMasterFence.class)
                .withPropertyValues("spring.config.location=classpath:/application.yml",
                        "REDIS_SENTINEL_NODES=" + nodes, "REDIS_SENTINEL_MASTER=enjoy-cache",
                        "CACHE_MASTER_PERMIT_FILE=" + Path.of(state.path("root").asText(), "permit.properties"));
        assertThat(host).isEqualTo("127.0.0.1");
        if (System.getenv("REDIS_SIM_PASSWORD") == null) {
            runner = runner.withPropertyValues("REDIS_PASSWORD=", "REDIS_SENTINEL_PASSWORD=");
        } else {
            runner = runner.withPropertyValues("REDIS_PASSWORD=" + System.getenv("REDIS_SIM_PASSWORD"),
                    "REDIS_SENTINEL_PASSWORD=" + System.getenv("REDIS_SIM_PASSWORD"));
        }
        for (var app : new ApplicationContextRunner[] {runner, runner.withPropertyValues("spring.profiles.active=prod")}) {
            app.run(context -> {
                assertThat(context).hasNotFailed();
                var fence = context.getBean(CacheMasterFence.class);
                assertThat(fence.managed()).isTrue();
                await().atMost(Duration.ofSeconds(10)).until(() -> fence.current().isPresent());
                String key = "enjoy-rent:sentinel-simulation:run";
                assertThat(context.getBean(StringRedisTemplate.class).opsForValue().get(key)).isEqualTo(expected);
                var client = context.getBean(RedissonClient.class);
                assertThat(client.getConfig().isSentinelConfig()).isTrue();
                assertThat(client.<String>getBucket(key, StringCodec.INSTANCE).get()).isEqualTo(expected);
            });
        }
    }
}
