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

/** Both clients use the Redis endpoints and database selected by Spring Boot. */
@Configuration(proxyBeanMethods = false)
public class CacheRedisConfiguration {
    @Bean(destroyMethod = "shutdown")
    @Lazy
    RedissonClient cacheRedissonClient(DataRedisProperties redis) {
        var config = new Config().setLazyInitialization(true);
        var sentinel = redis.getSentinel();
        String scheme = redis.getSsl().isEnabled() ? "rediss://" : "redis://";
        if (sentinel != null && sentinel.getMaster() != null) {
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

    private static String password(String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    static List<String> addresses(DataRedisProperties redis) {
        var nodes = redis.getSentinel().getNodes().stream().map(String::strip).distinct().toList();
        if (nodes.size() != 3 || nodes.stream().anyMatch(address -> {
            URI uri = URI.create("redis://" + address);
            return uri.getHost() == null || uri.getPort() < 1 || uri.getUserInfo() != null;
        })) throw new IllegalArgumentException("房源缓存需要三个不同的 Sentinel host:port");
        return nodes;
    }
}
