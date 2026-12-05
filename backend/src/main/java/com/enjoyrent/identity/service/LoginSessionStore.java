package com.enjoyrent.identity.service;

import com.enjoyrent.identity.config.JwtProperties;
import com.enjoyrent.infrastructure.cache.CacheMasterFence;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Duration;
import java.util.List;

/**
 * 基于Redis的登录状态存储组件，负责按登录标识保存用户归属、刷新凭证哈希和过期时间。
 * 提供登录创建、刷新轮换、有效性检查、剩余时长查询及撤销能力，供认证业务和JWT身份转换器使用。
 * 创建与轮换通过Lua原子执行，轮换不延长原有有效期；旧刷新凭证重用会撤销该次登录，不保存明文刷新凭证。
 */
@Component
@RequiredArgsConstructor
public class LoginSessionStore {
    private final StringRedisTemplate redis;
    private final JwtProperties properties;
    @Autowired(required = false)
    private CacheMasterFence fence;
    private static final String GUARD = CacheMasterFence.LUA_GUARD
            + "if not permitted(ARGV[#ARGV]) then return redis.error_reply('SESSION_PRIMARY_CHANGED') end\n";

    private static final DefaultRedisScript<Long> CREATE = new DefaultRedisScript<>(GUARD + """
            if redis.call('EXISTS', KEYS[1]) == 1 then return 0 end
            redis.call('HSET', KEYS[1], 'uid', ARGV[1], 'refresh', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            return 1
            """, Long.class);

    private static final DefaultRedisScript<String> ROTATE = new DefaultRedisScript<>(GUARD + """
            local uid = redis.call('HGET', KEYS[1], 'uid')
            if not uid then return '' end
            if redis.call('HGET', KEYS[1], 'refresh') ~= ARGV[1] then
                redis.call('DEL', KEYS[1])
                return ''
            end
            redis.call('HSET', KEYS[1], 'refresh', ARGV[2])
            return uid
            """, String.class);
    private static final DefaultRedisScript<String> OWNER = new DefaultRedisScript<>(GUARD + "return redis.call('HGET',KEYS[1],'uid')", String.class);
    private static final DefaultRedisScript<Long> REVOKE = new DefaultRedisScript<>(GUARD + "return redis.call('DEL',KEYS[1])", Long.class);
    private static final DefaultRedisScript<Long> REMAINING = new DefaultRedisScript<>(GUARD + "return redis.call('PTTL',KEYS[1])", Long.class);

    /**
     * 原子创建登录记录及其过期时间，保存用户ID和刷新凭证哈希，不保存明文刷新凭证。
     *
     * @param sid 本次登录唯一标识
     * @param userId 登录用户ID
     * @param refreshHash 刷新凭证的SHA-256哈希
     * @param ttl 本次登录的最长有效期
     * @throws IllegalStateException 登录标识已存在或脚本未确认创建成功
     */
    public void create(String sid, long userId, String refreshHash, Duration ttl) {
        var login = session(sid);
        Long result = redis.execute(CREATE, List.of(login.key()), Long.toString(userId),
                refreshHash, Long.toString(ttl.toMillis()), login.runId());
        if (!Long.valueOf(1).equals(result)) {
            throw new IllegalStateException("创建登录状态失败");
        }
    }

    /**
     * 原子比较旧刷新哈希并写入新哈希，保留登录记录原有的过期时间。
     * 记录不存在时返回空字符串；哈希不匹配时撤销登录并返回空字符串。
     *
     * @param sid 本次登录标识
     * @param oldHash 客户端提交的旧刷新凭证哈希
     * @param newHash 刷新成功后应保存的新凭证哈希
     * @return 校验成功时返回用户ID字符串，否则为空字符串
     */
    public String rotate(String sid, String oldHash, String newHash) {
        var login = session(sid);
        return redis.execute(ROTATE, List.of(login.key()), oldHash, newHash, login.runId());
    }

    /**
     * 检查Redis中的登录记录是否仍存在且归属于指定用户；过期或已撤销记录返回false。
     *
     * @param sid JWT携带的登录标识
     * @param userId JWT声明的用户ID
     * @return 登录记录属于该用户且仍存在时为true
     */
    public boolean active(String sid, long userId) {
        var login = session(sid);
        Object owner = login.runId().isEmpty() ? redis.opsForHash().get(login.key(), "uid")
                : redis.execute(OWNER, List.of(login.key()), login.runId());
        return Long.toString(userId).equals(owner);
    }

    /**
     * 删除指定登录记录，使同一sid签发的访问Token和刷新凭证失效；重复删除无副作用。
     *
     * @param sid 要撤销的登录标识
     */
    public void revoke(String sid) {
        var login = session(sid);
        if (login.runId().isEmpty()) redis.delete(login.key());
        else redis.execute(REVOKE, List.of(login.key()), login.runId());
    }

    /**
     * 读取登录记录剩余有效期，供签发结果前检查登录是否已经失效。
     *
     * @param sid 本次登录标识
     * @return 剩余时长；记录不存在、无有效TTL或已过期时返回零
     */
    public Duration remaining(String sid) {
        var login = session(sid);
        Long milliseconds = login.runId().isEmpty() ? redis.getExpire(login.key(), java.util.concurrent.TimeUnit.MILLISECONDS)
                : redis.execute(REMAINING, List.of(login.key()), login.runId());
        return Duration.ofMillis(milliseconds == null ? 0 : Math.max(0, milliseconds));
    }

    /**
     * 为登录标识构造带认证命名空间的Redis键；花括号部分作为Redis Cluster哈希标签。
     *
     * @param sid 本次登录唯一标识
     * @return 当前项目命名空间内的登录记录键
     */
    private record Session(String key, String runId) {}

    private Session session(String sid) {
        String suffix = ":login:{" + sid + "}";
        if (fence == null || !fence.managed()) return new Session(properties.redisNamespace() + suffix, "");
        var permit = fence.current().orElseThrow(() -> new DataAccessResourceFailureException("登录状态待核对"));
        return new Session(properties.redisNamespace() + ":" + permit.token() + suffix, permit.runId());
    }
}
