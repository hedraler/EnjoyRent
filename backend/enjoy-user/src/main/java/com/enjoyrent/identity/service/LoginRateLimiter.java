package com.enjoyrent.identity.service;

import com.enjoyrent.identity.config.JwtProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Locale;

/**
 * 登录请求限流组件，负责使用Redis原子计数限制来源IP以及来源IP与账号组合的请求频率。
 * 由TokenController在验证账号密码前调用，超限时拒绝请求。
 * 仅使用实际连接地址，不信任客户端自行提交的X-Forwarded-For，账号维度不区分用户名大小写。
 */
@Component
@RequiredArgsConstructor
public class LoginRateLimiter {
    /** Spring提供的Redis操作组件，用于执行原子计数脚本并保存限流计数。 */
    private final StringRedisTemplate redis;

    /** app.auth下的认证配置；本类使用redisNamespace为限流键添加项目专属前缀。 */
    private final JwtProperties properties;
    private static final DefaultRedisScript<Long> LIMIT = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            return n
            """, Long.class);

    /**
     * 按顺序检查来源IP以及“来源IP＋用户名”的登录请求频率。
     * 每个计数窗口从首次请求开始持续60秒，分别最多允许60次和10次。
     * 用户名统一转为小写参与计数，避免改变大小写绕过同一账号的限制。
     *
     * @param address 服务器取得的实际连接IP地址，不使用客户端自报的转发请求头
     * @param username 已通过请求参数校验的登录用户名
     * @throws ResponseStatusException 任一计数超过上限或脚本未返回计数时，返回HTTP 429
     * @throws org.springframework.dao.DataAccessException Redis访问失败时向外传播，由异常处理器返回服务不可用
     */
    public void check(String address, String username) {
        checkKey("ip:" + TokenLoginService.hash(address), 60);
        checkKey("account:" + TokenLoginService.hash(address + "\n"
                + username.toLowerCase(Locale.ROOT)), 10);
    }

    /**
     * 为一个限流维度拼接Redis键，执行Lua脚本递增计数，并检查是否超出上限。
     * 脚本仅在首次计数时设置60秒过期时间，后续请求不延长窗口；超限请求也会计数。
     *
     * @param suffix 限流键后缀，包含维度标识以及IP或“IP＋用户名”的哈希
     * @param maximum 当前窗口允许的最大次数，计数等于该值时仍允许请求
     * @throws ResponseStatusException 当前计数为空或大于maximum时，返回HTTP 429
     * @throws org.springframework.dao.DataAccessException Redis脚本执行失败时向外传播
     */
    private void checkKey(String suffix, long maximum) {
        Long count = redis.execute(LIMIT, List.of(properties.redisNamespace() + ":limit:" + suffix));
        if (count == null || count > maximum) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "请求过于频繁，请稍后重试");
        }
    }
}
