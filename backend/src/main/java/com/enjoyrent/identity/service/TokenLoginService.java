package com.enjoyrent.identity.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enjoyrent.identity.config.JwtProperties;
import com.enjoyrent.identity.dto.*;
import com.enjoyrent.identity.exception.AuthException;
import com.enjoyrent.identity.mapper.AppUserMapper;
import com.enjoyrent.identity.mapper.UserRoleMapper;
import com.enjoyrent.identity.model.AppUser;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * 双Token认证业务服务，负责验证账号密码、创建登录、轮换刷新凭证、查询当前用户和撤销登录。
 * 协调账号及角色查询、JwtTokenService和Redis登录状态存储，生成交给控制器的认证结果。
 * 刷新保持该次登录的原始有效期，配合登录存储实现刷新重用检测和退出后的凭证失效。
 */
@Service
@RequiredArgsConstructor
public class TokenLoginService {
    private final AppUserMapper users;
    private final UserRoleMapper roles;
    private final PasswordEncoder passwords;
    private final JwtTokenService tokens;
    private final LoginSessionStore sessions;
    private final JwtProperties properties;
    private final SecureRandom random = new SecureRandom();
    private String dummyHash;

    /**
     * 初始化一个占位密码哈希，使未知账号也执行一次密码验证计算，降低账号存在性被时序探测的差异。
     */
    @PostConstruct
    void prepareDummyHash() {
        dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    /**
     * 验证账号密码与启用状态，创建独立登录记录和随机刷新凭证，再签发访问JWT。
     *
     * @param request 经过控制器参数校验的登录请求
     * @return 含双Token与用户信息的登录结果
     * @throws AuthException 用户名、密码不匹配或账号已停用
     */
    public TokenResponse login(LoginRequest request) {
        AppUser user = users.selectOne(new LambdaQueryWrapper<AppUser>()
                .eq(AppUser::getUsername, request.username()));
        // 未知账号仍计算一次密码，对外不区分账号不存在、密码错误和账号停用。
        String storedHash = user == null ? dummyHash : user.getPasswordHash();
        boolean matches = request.password().getBytes(StandardCharsets.UTF_8).length <= 72
                && passwords.matches(request.password(), storedHash);
        if (!matches || user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            throw new AuthException(40102, "用户名或密码错误");
        }
        String sid = UUID.randomUUID().toString();
        String refresh = newRefresh(sid);
        sessions.create(sid, user.getId(), hash(refresh), properties.refreshTtl());
        return result(user, sid, refresh);
    }

    /**
     * 校验并原子轮换刷新凭证，再检查账号状态，返回同一次登录下的新双Token。
     * 旧凭证重用会使Redis撤销该登录，刷新不会延长登录最长有效期。
     *
     * @param refresh 客户端显式提交的当前刷新凭证
     * @return 新的访问JWT和刷新凭证
     * @throws AuthException 凭证格式错误、登录失效、凭证重用或账号不可用
     */
    public TokenResponse refresh(String refresh) {
        String sid = parseSid(refresh);
        String replacement = newRefresh(sid);
        String owner = sessions.rotate(sid, hash(refresh), hash(replacement));
        if (owner == null || owner.isEmpty()) {
            throw invalidRefresh();
        }
        AppUser user = users.selectById(Long.parseLong(owner));
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            sessions.revoke(sid);
            throw invalidRefresh();
        }
        return result(user, sid, replacement);
    }

    /**
     * 查询用户的最新账号与角色信息，拒绝不存在或已停用的账号。
     *
     * @param userId 已认证JWT中声明的用户ID
     * @return 不含密码哈希的用户公开信息
     * @throws AuthException 账号不存在或已停用
     */
    public CurrentUserResponse currentUser(long userId) {
        AppUser user = users.selectById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            throw new AuthException(40103, "登录已失效，请重新登录");
        }
        return view(user);
    }

    /**
     * 按刷新凭证撤销对应登录，先通过轮换脚本检查凭证再删除登录记录；空凭证不执行操作。
     *
     * @param refresh 待撤销登录的刷新凭证
     * @throws AuthException 非空凭证的格式不合法
     */
    public void logout(String refresh) {
        if (refresh == null || refresh.isBlank()) {
            return;
        }
        String sid = parseSid(refresh);
        sessions.rotate(sid, hash(refresh), "revoked");
        sessions.revoke(sid);
    }

    /**
     * 签发访问JWT并复核登录剩余有效期，将双Token与用户信息组合成响应。
     *
     * @param user 已验证可用的用户账号
     * @param sid 本次登录唯一标识
     * @param refresh 本次要交给客户端保存的刷新凭证
     * @return 可供控制器返回的双Token响应
     * @throws AuthException 登录记录在处理过程中已经失效
     */
    private TokenResponse result(AppUser user, String sid, String refresh) {
        Jwt access = tokens.issue(user.getId(), sid);
        if (sessions.remaining(sid).isZero()) {
            throw invalidRefresh();
        }
        return new TokenResponse(access.getTokenValue(), refresh, "Bearer",
                properties.accessTtl().toSeconds(), view(user));
    }

    /**
     * 将账号实体转换为公开用户信息，并查询最新角色，避免将密码哈希返回给客户端。
     *
     * @param user 数据库中的账号实体
     * @return 用户ID、用户名和当前角色
     */
    private CurrentUserResponse view(AppUser user) {
        return new CurrentUserResponse(user.getId(), user.getUsername(), roles.findRoles(user.getId()));
    }

    /**
     * 使用安全随机数生成256位秘密，与登录标识组合为刷新凭证；随机部分使用无填充Base64URL编码。
     *
     * @param sid 本次登录唯一标识
     * @return 形如sid.随机秘密的刷新凭证
     */
    private String newRefresh(String sid) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return sid + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    /**
     * 检查刷新凭证的结构并提取登录标识；本方法仅校验格式，真实有效性由Redis记录校验。
     *
     * @param refresh 客户端提交的刷新凭证
     * @return 凭证前部的UUID登录标识
     * @throws AuthException 凭证为空或不符合约定格式
     */
    private String parseSid(String refresh) {
        if (refresh == null || !refresh.matches(
                "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.[A-Za-z0-9_-]{43}")) {
            throw invalidRefresh();
        }
        return refresh.substring(0, 36);
    }

    /**
     * 计算字符串的SHA-256十六进制哈希，用于刷新凭证存储及限流键构造。
     *
     * @param value 要计算哈希的原始字符串
     * @return 64个十六进制字符组成的哈希
     * @throws IllegalStateException 运行环境不支持SHA-256
     */
    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256不可用", exception);
        }
    }

    /**
     * 创建统一的刷新失效异常，避免向客户端暴露凭证失效的内部原因。
     *
     * @return 错误码40103的认证异常
     */
    private AuthException invalidRefresh() {
        return new AuthException(40103, "登录已失效，请重新登录");
    }

}
