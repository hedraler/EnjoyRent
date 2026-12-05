package com.enjoyrent.infrastructure.cache;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import io.lettuce.core.ClientOptions;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.connection.RedisStringCommands.SetOption;
import org.springframework.data.redis.core.types.Expiration;

/** Atomic operations on data and its independently expiring, longer-lived version fence. */
final class VersionedRedisStore {
    // Versions are unsigned decimal strings. Lua numbers cannot represent all MySQL BIGINT values.
    private static final String LESS = """
            local function less(a,b)
              if #a ~= #b then return #a < #b end
              return a < b
            end
            """;
    // The final script argument is always the expected physical master, empty only in standalone mode.
    private static final String GUARD = CacheMasterFence.LUA_GUARD + """
            if not permitted(ARGV[#ARGV]) then return redis.error_reply('CACHE_PRIMARY_CHANGED') end
            table.remove(ARGV)
            """;
    private static final byte[] CHECK_MASTER = (CacheMasterFence.LUA_GUARD
            + " if permitted(ARGV[1]) then return 1 else return 0 end").getBytes(StandardCharsets.UTF_8);
    private static final DefaultRedisScript<List> READ = new DefaultRedisScript<>(GUARD + """
            local v = redis.call('GET',KEYS[2])
            if not v then return {} end
            local result = {v}
            local t = redis.call('TYPE',KEYS[1]).ok
            if #ARGV == 0 and t == 'string' then
              result[2] = redis.call('GET',KEYS[1])
            elseif #ARGV > 0 and t == 'hash' then
              local fields = redis.call('HMGET',KEYS[1],unpack(ARGV))
              for i=1,#ARGV do
                if not fields[i] then return {v} end
                result[i+1] = fields[i]
              end
            end
            return result
            """, List.class);

    private static final DefaultRedisScript<String> FILL = new DefaultRedisScript<>(GUARD + LESS + """
            local v = redis.call('GET',KEYS[2])
            if not v then return '' end
            if v ~= ARGV[1] or less(ARGV[2],v) then return v end
            redis.call('DEL',KEYS[1])
            if ARGV[5] == 'string' then
              redis.call('SET',KEYS[1],ARGV[6],'PX',ARGV[3])
            elseif ARGV[5] == 'hash' then
              redis.call('HSET',KEYS[1],unpack(ARGV,6))
              redis.call('PEXPIRE',KEYS[1],ARGV[3])
            end
            redis.call('SET',KEYS[2],ARGV[2],'PX',ARGV[4])
            return 'OK'
            """, String.class);
    private static final DefaultRedisScript<String> INVALIDATE = new DefaultRedisScript<>(GUARD + LESS + """
            local v = redis.call('GET',KEYS[2])
            if not v then return '' end
            if less(v,ARGV[1]) then
              redis.call('SET',KEYS[2],ARGV[1],'PX',ARGV[2])
              redis.call('DEL',KEYS[1])
              return ARGV[1]
            end
            return v
            """, String.class);

    record Entry(long marker, List<String> fields) {}
    /** Only Redis exceptions are eligible for a bounded database fallback. */
    static final class Unavailable extends RuntimeException {
        Unavailable(RuntimeException cause) { super(cause); }
    }
    private static final class SourceError extends RuntimeException {
        SourceError(RuntimeException cause) { super(cause); }
    }

    private final StringRedisTemplate redis;
    private final LongConsumer commands;
    private final String master;
    private final VersionedRedisStore sessionOwner;
    private LettuceConnectionFactory watchedFactory;
    private StringRedisTemplate watchedRedis;

    VersionedRedisStore(StringRedisTemplate redis, LongConsumer commands) {
        this(redis, commands, "", null);
    }

    private VersionedRedisStore(StringRedisTemplate redis, LongConsumer commands, String master, VersionedRedisStore sessionOwner) {
        this.redis = redis;
        this.commands = commands;
        this.master = master;
        this.sessionOwner = sessionOwner;
    }

    VersionedRedisStore forMaster(String runId) { return new VersionedRedisStore(redis, commands, runId, this); }
    private static long markerTtl() { return ThreadLocalRandom.current().nextLong(86_400_000L, 108_000_001L); }

    private static List<String> keys(String key) { return List.of(key, key + ":version"); }

    private <T> T execute(Supplier<T> operation) {
        commands.accept(1);
        try {
            return operation.get();
        } catch (DataAccessException failure) {
            throw new Unavailable(failure);
        }
    }

    @SuppressWarnings("unchecked")
    Entry read(String key, List<String> fields) {
        var args = new ArrayList<>(fields);
        args.add(master);
        List<String> raw = execute(() -> redis.execute(READ, keys(key), args.toArray()));
        return raw.isEmpty() ? new Entry(-1, List.of())
                : new Entry(Long.parseLong(raw.getFirst()), raw.subList(1, raw.size()));
    }

    /** Null means a successful conditional write. -1 means the marker vanished. */
    <T> Long fill(String key, long observed, VersionedCacheLoader.Snapshot<T> candidate,
                  VersionedCacheLoader<T> loader, List<String> fields) {
        List<String> args = new ArrayList<>();
        args.add(Long.toString(observed));
        args.add(Long.toString(candidate.version()));
        long ttl = loader.redisTtl().toMillis();
        if (ttl < 1) throw new IllegalArgumentException("缓存 TTL 必须为正数");
        args.add(Long.toString(ttl));
        args.add(Long.toString(markerTtl()));
        if (candidate.value() == null) {
            args.add("absent");
        } else {
            List<String> encoded = loader.encode(candidate);
            if (encoded.size() != Math.max(1, fields.size()) || encoded.stream().anyMatch(java.util.Objects::isNull))
                throw new IllegalArgumentException("Redis 编码字段数量或内容不正确");
            args.add(fields.isEmpty() ? "string" : "hash");
            for (int i = 0; i < encoded.size(); i++) {
                if (!fields.isEmpty()) args.add(fields.get(i));
                args.add(encoded.get(i));
            }
        }
        args.add(master);
        String result = execute(() -> redis.execute(FILL, keys(key), args.toArray()));
        if ("OK".equals(result)) return null;
        return result.isEmpty() ? -1L : Long.parseLong(result);
    }

    long invalidate(String key, long version) {
        String floor = execute(() -> redis.execute(INVALIDATE, keys(key), Long.toString(version),
                Long.toString(markerTtl()), master));
        return floor.isEmpty() ? -1 : Long.parseLong(floor);
    }

    void broadcast(String channel, String message) {
        execute(() -> redis.convertAndSend(channel, message));
    }

    /** WATCH, recheck, a new primary read, and EXEC all belong to this one connection/session.
     * A WATCH conflict signals a full retry, including reading the authoritative row again. */
    boolean initializeMissing(String key, Supplier<Long> sourceVersion) {
        byte[] data = key.getBytes(StandardCharsets.UTF_8);
        byte[] marker = (key + ":version").getBytes(StandardCharsets.UTF_8);
        try {
            return Boolean.TRUE.equals(watchedSession().execute((RedisCallback<Boolean>) connection ->
                    initialize(connection, data, marker, sourceVersion)));
        } catch (SourceError failure) {
            throw (RuntimeException) failure.getCause();
        } catch (DataAccessException failure) {
            throw new Unavailable(failure);
        }
    }

    /** WATCH belongs to a physical socket. A socket lost during the primary read must abort this attempt,
     * even if the application's ordinary Lettuce client has already reconnected and can serve commands. */
    private synchronized StringRedisTemplate watchedSession() {
        if (sessionOwner != null) return sessionOwner.watchedSession();
        if (watchedRedis != null) return watchedRedis;
        if (!(redis.getConnectionFactory() instanceof LettuceConnectionFactory original)) return redis;
        var options = original.getClientConfiguration();
        var nativeClient = original.getRequiredNativeClient();
        var client = LettuceClientConfiguration.builder().clientResources(nativeClient.getResources())
                .clientOptions(nativeClient.getOptions().mutate().autoReconnect(false)
                        .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS).build())
                .commandTimeout(options.getCommandTimeout())
                .shutdownTimeout(options.getShutdownTimeout()).shutdownQuietPeriod(options.getShutdownQuietPeriod());
        options.getClientName().ifPresent(client::clientName);
        options.getRedisCredentialsProviderFactory().ifPresent(client::redisCredentialsProviderFactory);
        if (options.isUseSsl()) {
            var ssl = client.useSsl().verifyPeer(options.getVerifyMode());
            if (options.isStartTls()) ssl.startTls();
        }
        RedisConfiguration server = original.getStandaloneConfiguration();
        if (original.getSentinelConfiguration() != null) server = original.getSentinelConfiguration();
        if (original.getSocketConfiguration() != null) server = original.getSocketConfiguration();
        var factory = new LettuceConnectionFactory(server, client.build());
        factory.setShareNativeConnection(false);
        factory.afterPropertiesSet();
        watchedFactory = factory;
        watchedRedis = new StringRedisTemplate(factory);
        return watchedRedis;
    }

    synchronized void close() {
        if (watchedFactory != null) {
            watchedFactory.destroy();
            watchedFactory = null;
            watchedRedis = null;
        }
    }

    /** Returns true only for a confirmed missing source row. Success and WATCH conflicts both restart at L2. */
    private boolean initialize(RedisConnection connection, byte[] data, byte[] marker, Supplier<Long> sourceVersion) {
        if (!master.isEmpty()) {
            commands.accept(1);
            Long permitted = connection.scriptingCommands().eval(CHECK_MASTER, ReturnType.INTEGER, 0,
                    master.getBytes(StandardCharsets.US_ASCII));
            if (!Long.valueOf(1).equals(permitted))
                throw new Unavailable(new IllegalStateException("Redis 主节点已变更"));
        }
        connection.watch(marker);
        commands.accept(1);
        boolean watched = true;
        try {
            commands.accept(1);
            if (connection.stringCommands().get(marker) != null) return false;
            Long version;
            try {
                version = sourceVersion.get();
            } catch (RuntimeException failure) {
                throw new SourceError(failure);
            }
            if (version == null) return true;
            if (version < 0) throw new IllegalArgumentException("数据库版本不能为负");
            connection.multi();
            commands.accept(1);
            connection.stringCommands().set(marker, Long.toString(version).getBytes(StandardCharsets.US_ASCII),
                    Expiration.milliseconds(markerTtl()), SetOption.UPSERT);
            connection.keyCommands().del(data);
            commands.accept(2);
            connection.exec();
            commands.accept(1);
            watched = false;
            return false;
        } finally {
            if (watched) {
                commands.accept(1);
                if (connection.isQueueing()) connection.discard();
                else connection.unwatch();
            }
        }
    }
}
