package com.enjoyrent.infrastructure.cache;

import java.net.URI;
import java.util.List;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.ReadMode;
import org.redisson.config.SubscriptionMode;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/** 让 Redisson 与 Spring Boot 的 Lettuce 使用相同的主节点、认证信息和逻辑库。 */
@Configuration(proxyBeanMethods = false)
public class CacheRedisConfiguration {
    /** 哨兵模式始终从主节点读取和订阅。单机分支供测试使用。 */
    @Bean(destroyMethod = "shutdown")
    @Lazy
    RedissonClient cacheRedissonClient(DataRedisProperties redis) {
        var config = new Config().setLazyInitialization(true);
        var sentinel = redis.getSentinel();
        String scheme = redis.getSsl().isEnabled() ? "rediss://" : "redis://";
        if (sentinel != null) {
            var servers = config.useSentinelServers().setMasterName(sentinel.getMaster())
                    .setReadMode(ReadMode.MASTER).setSubscriptionMode(SubscriptionMode.MASTER)
                    .addSentinelAddress(addresses(redis).stream().map(a -> scheme + a).toArray(String[]::new))
                    .setDatabase(redis.getDatabase()).setUsername(redis.getUsername()).setPassword(password(redis.getPassword()))
                    .setSentinelUsername(sentinel.getUsername()).setSentinelPassword(password(sentinel.getPassword()));
            if (redis.getTimeout() != null) servers.setTimeout(Math.toIntExact(redis.getTimeout().toMillis()));
            if (redis.getConnectTimeout() != null) servers.setConnectTimeout(Math.toIntExact(redis.getConnectTimeout().toMillis()));
        } else {
            var server = config.useSingleServer().setAddress(scheme + redis.getHost() + ":" + redis.getPort())
                    .setDatabase(redis.getDatabase()).setUsername(redis.getUsername()).setPassword(password(redis.getPassword()));
            if (redis.getTimeout() != null) server.setTimeout(Math.toIntExact(redis.getTimeout().toMillis()));
            if (redis.getConnectTimeout() != null) server.setConnectTimeout(Math.toIntExact(redis.getConnectTimeout().toMillis()));
        }
        return Redisson.create(config);
    }

    /** 无密码的测试实例不发送 AUTH。 */
    private static String password(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    /** 许可投票和 Redisson 共用三个不同的哨兵，拒绝残留的其他连接模式。 */
    static List<String> addresses(DataRedisProperties redis) {
        var sentinel = redis.getSentinel();
        if (sentinel == null || sentinel.getMaster() == null || sentinel.getMaster().isBlank()) {
            throw new IllegalArgumentException("请配置 Redis 哨兵主节点组名 REDIS_SENTINEL_MASTER");
        }
        if (redis.getUrl() != null || redis.getCluster() != null || redis.getMasterreplica() != null) {
            throw new IllegalArgumentException("Redis 哨兵模式不能同时指定 URL、Cluster 或静态主从连接");
        }
        var nodes = sentinel.getNodes() == null ? List.<String>of()
                : sentinel.getNodes().stream().map(String::strip).distinct().toList();
        if (nodes.size() != 3 || nodes.stream().anyMatch(address -> {
            URI uri = URI.create("redis://" + address);
            return uri.getHost() == null || uri.getPort() < 1 || uri.getPort() > 65535 || uri.getUserInfo() != null;
        })) throw new IllegalArgumentException("REDIS_SENTINEL_NODES 需要三个不同的哨兵地址 host:port");
        return nodes;
    }
}
