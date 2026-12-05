package com.enjoyrent.infrastructure.cache;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.sentinel.api.StatefulRedisSentinelConnection;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Deployment grants a single recovery namespace. Redis alone cannot re-authorize a rolled-back copy. */
@Component
public class CacheMasterFence {
    public record Permit(String runId, long configEpoch, String recoveryId) {
        public Permit {
            if (!runId.matches("[0-9a-f]{40}") || configEpoch < 0 || !recoveryId.matches("[a-zA-Z0-9_-]{1,80}"))
                throw new IllegalArgumentException("无效的 Redis 主节点恢复许可");
        }
        public String token() { return runId + "-" + configEpoch + "-" + recoveryId; }
    }

    /** This check runs on the same physical Redis server as the protected command. */
    public static final String LUA_GUARD = """
            local function permitted(runId)
              if runId == '' then return true end
              local id = string.match(redis.call('INFO','server'),'run_id:(%x+)')
              local role = string.match(redis.call('INFO','replication'),'role:(%a+)')
              return id == runId and role == 'master'
            end
            """;
    private static final DefaultRedisScript<Long> PROBE = new DefaultRedisScript<>(
            LUA_GUARD + "return permitted(ARGV[1]) and 1 or 0", Long.class);
    private final StringRedisTemplate redis;
    private final String manifest;
    private final String master;
    private final RedisClient client;
    private final List<RedisURI> peers;
    private final Map<RedisURI, CompletableFuture<StatefulRedisSentinelConnection<String,String>>> connections = new HashMap<>();
    private Permit active;
    private final Set<Permit> retired = new HashSet<>();

    public CacheMasterFence(DataRedisProperties config, StringRedisTemplate redis,
                            @Value("${app.cache.topology.manifest:}") String manifest) {
        this.redis = redis;
        this.manifest = manifest;
        var sentinel = config.getSentinel();
        master = sentinel == null ? null : sentinel.getMaster();
        if (master == null) {
            peers = List.of();
            client = null;
            return;
        }
        peers = CacheRedisConfiguration.addresses(config).stream().map(address -> {
            URI target = URI.create("redis://" + address);
            var uri = RedisURI.Builder.redis(target.getHost(), target.getPort()).withSsl(config.getSsl().isEnabled())
                    .withTimeout(Duration.ofMillis(750));
            if (sentinel.getUsername() != null)
                uri.withAuthentication(sentinel.getUsername(), Objects.toString(sentinel.getPassword(),"").toCharArray());
            else if (sentinel.getPassword() != null && !sentinel.getPassword().isEmpty())
                uri.withPassword(sentinel.getPassword().toCharArray());
            return uri.build();
        }).toList();
        client = RedisClient.create();
        client.setOptions(ClientOptions.builder().disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .requestQueueSize(256).build());
    }

    public boolean managed() { return master != null; }

    /** Each decision uses a fresh quorum. Requests already checking the same grant can share an in-flight vote. */
    public Optional<Permit> current() {
        if (!managed() || manifest.isBlank()) return Optional.empty();
        Permit observed;
        synchronized (this) { observed = active; }
        try {
            Permit grant = readGrant();
            synchronized (this) {
                if (retired.contains(grant)) return lost(observed);
            }
            if (!vote(grant).get(850, TimeUnit.MILLISECONDS)
                    || !Long.valueOf(1).equals(redis.execute(PROBE, List.of(), grant.runId()))
                    || !grant.equals(readGrant())) return lost(observed);
            synchronized (this) {
                if (retired.contains(grant) || (active != null && !active.equals(grant) && !active.equals(observed)))
                    return Optional.empty();
                if (active != null && !grant.equals(active)) retired.add(active);
                active = grant;
                return Optional.of(grant);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return lost(observed);
        } catch (IOException | RuntimeException | ExecutionException | TimeoutException ex) {
            return lost(observed);
        }
    }

    /** When this node loses verified topology, an outage-time DB commit may have skipped cache invalidation. */
    private synchronized Optional<Permit> lost(Permit observed) {
        if (observed != null) {
            retired.add(observed);
            if (observed.equals(active)) active = null;
        }
        return Optional.empty();
    }

    private Permit readGrant() throws IOException {
        var properties = new Properties();
        try (var in = Files.newInputStream(Path.of(manifest))) { properties.load(in); }
        return new Permit(properties.getProperty("runId", ""), Long.parseLong(properties.getProperty("configEpoch", "")),
                properties.getProperty("recoveryId", ""));
    }

    private Permit pending;
    private CompletableFuture<Boolean> quorum;

    private synchronized CompletableFuture<Boolean> vote(Permit grant) {
        if (grant.equals(pending) && !quorum.isDone()) return quorum;
        pending = grant;
        var result = new CompletableFuture<Boolean>();
        quorum = result;
        var distinct = ConcurrentHashMap.<String>newKeySet();
        var remaining = new java.util.concurrent.atomic.AtomicInteger(peers.size());
        for (var uri : peers) {
            var connection = connections.get(uri);
            if (connection == null || connection.isCompletedExceptionally()) {
                connection = client.connectSentinelAsync(StringCodec.UTF8, uri);
                connections.put(uri, connection);
            }
            connection.thenCompose(c -> c.async().master(master).thenCombine(c.async().info("server"), (m, info) -> {
                if (!grant.runId().equals(m.get("runid")) || !Long.toString(grant.configEpoch()).equals(m.get("config-epoch"))
                        || !"master".equals(m.get("flags")) || !"master".equals(m.get("role-reported")) || !"2".equals(m.get("quorum")))
                    return "";
                return info.lines().filter(l -> l.startsWith("run_id:")).map(l -> l.substring(7)).findFirst().orElse("");
            })).whenComplete((identity, failure) -> {
                if (failure == null && identity.matches("[0-9a-f]{40}") && distinct.add(identity) && distinct.size() >= 2)
                    result.complete(true);
                if (remaining.decrementAndGet() == 0) result.complete(false);
            });
        }
        return result.completeOnTimeout(false, 750, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void close() {
        if (client != null) client.shutdown();
    }
}
