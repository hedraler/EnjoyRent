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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** 核验部署方签发的 Redis 主节点恢复许可，隔离不同恢复代的缓存和登录记录。回滚后的 Redis 副本不能凭自身数据恢复授权。 */
@Component
public class CacheMasterFence {
    private static final Logger log = LoggerFactory.getLogger(CacheMasterFence.class);

    /** 用主进程标识、哨兵配置纪元和部署方的恢复编号共同标识一次许可。 */
    public record Permit(String runId, long configEpoch, String recoveryId) {
        /** 校验主进程标识格式、非负配置纪元及恢复编号的长度和可用字符。 */
        public Permit {
            if (!runId.matches("[0-9a-f]{40}") || configEpoch < 0 || !recoveryId.matches("[a-zA-Z0-9_-]{1,80}"))
                throw new IllegalArgumentException("无效的 Redis 主节点恢复许可");
        }
        /** 拼接三项许可标识，供缓存和登录记录划分本次恢复的命名空间。 */
        public String token() { return runId + "-" + configEpoch + "-" + recoveryId; }
    }

    /** 在实际执行受保护命令的 Redis 实例上核验主进程标识和当前主从角色。 */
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

    /** 启动时校验哨兵参数，只有单机测试可以跳过许可。运行中的许可变化仍在每次访问时核验。 */
    public CacheMasterFence(DataRedisProperties config, StringRedisTemplate redis, Environment environment,
                            @Value("${app.cache.topology.manifest:}") String manifest) {
        this.redis = redis;
        this.manifest = manifest;
        var sentinel = config.getSentinel();
        if (sentinel == null && environment.matchesProfiles("test & !prod")) {
            master = null;
            peers = List.of();
            client = null;
            return;
        }
        var addresses = CacheRedisConfiguration.addresses(config);
        master = sentinel.getMaster();
        if (manifest.isBlank()) {
            throw new IllegalStateException("请通过 CACHE_MASTER_PERMIT_FILE 指定 Redis 主节点许可文件");
        }
        peers = addresses.stream().map(address -> {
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

    /** 判断当前连接是否由哨兵和部署许可共同管理。 */
    public boolean managed() { return master != null; }

    /** 每次访问重新核对哨兵法定票数、实际 Redis 主节点及许可文件。并发请求只共享针对同一许可且尚未结束的投票。 */
    public Optional<Permit> current() {
        if (!managed() || manifest.isBlank()) return Optional.empty();
        Permit observed;
        synchronized (this) { observed = active; }
        try {
            Permit grant = readGrant();
            synchronized (this) {
                if (retired.contains(grant)) return lost(observed, "已撤销的许可再次出现");
            }
            if (!vote(grant).get(850, TimeUnit.MILLISECONDS)) {
                return lost(observed, "未在时限内取得哨兵多数确认");
            }
            if (!Long.valueOf(1).equals(redis.execute(PROBE, List.of(), grant.runId()))) {
                return lost(observed, "实际主节点身份或角色不符");
            }
            if (!grant.equals(readGrant())) {
                return lost(observed, "核验期间许可发生变化");
            }
            synchronized (this) {
                if (retired.contains(grant) || (active != null && !active.equals(grant) && !active.equals(observed)))
                    return Optional.empty();
                if (active != null && !grant.equals(active)) retired.add(active);
                active = grant;
                return Optional.of(grant);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return lost(observed, "核验线程中断");
        } catch (IOException | IllegalArgumentException ex) {
            return lost(observed, "许可文件不可读或格式错误");
        } catch (ExecutionException | TimeoutException ex) {
            return lost(observed, "哨兵投票异常或等待超时");
        } catch (RuntimeException ex) {
            return lost(observed, "Redis 核验异常");
        }
    }

    /** 撤回失去拓扑确认的旧许可。仅在活动许可失效时记录原因，避免输出连接信息或重复告警。 */
    private synchronized Optional<Permit> lost(Permit observed, String reason) {
        if (observed != null) {
            retired.add(observed);
            if (observed.equals(active)) {
                active = null;
                log.warn("当前 Redis 主节点许可已撤销，需核对拓扑并重新授权。原因：{}", reason);
            }
        }
        return Optional.empty();
    }

    /** 从部署方维护的本地文件读取并校验主进程、配置纪元和恢复编号。 */
    private Permit readGrant() throws IOException {
        var properties = new Properties();
        try (var in = Files.newInputStream(Path.of(manifest))) { properties.load(in); }
        return new Permit(properties.getProperty("runId", ""), Long.parseLong(properties.getProperty("configEpoch", "")),
                properties.getProperty("recoveryId", ""));
    }

    private Permit pending;
    private CompletableFuture<Boolean> quorum;

    /** 向各哨兵核对主节点身份、角色与纪元，至少两个不同哨兵赞同才通过，超时按未通过处理。 */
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

    /** 关闭专用于哨兵投票的 Lettuce 客户端，单机测试无需释放该资源。 */
    @PreDestroy
    void close() {
        if (client != null) client.shutdown();
    }
}
