package com.enjoyrent.identity.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.identity.dto.*;
import com.enjoyrent.identity.exception.AuthException;
import com.enjoyrent.identity.service.LoginRateLimiter;
import com.enjoyrent.identity.service.TokenLoginService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/**
 * 双Token认证控制器，提供登录、刷新、退出和当前用户查询接口。
 * 负责校验请求参数、在登录前检查请求频率，并调用TokenLoginService处理认证业务，统一返回认证结果。
 * 刷新与退出读取JSON请求体中的Refresh Token，不读写认证Cookie。
 */
@RestController
@RequiredArgsConstructor
public class TokenController {
    private final TokenLoginService logins;
    private final LoginRateLimiter limiter;

    /**
     * 接收合法登录请求，先检查来源IP和账号的请求频率，再验证账号密码并返回双Token。
     *
     * @param body    经过参数校验的用户名与密码
     * @param request 用于取得实际连接IP的HTTP请求
     * @return Access Token、Refresh Token及用户信息
     */
    @PostMapping("/api/auth/login")
    public ApiResponse<TokenResponse> login(@Valid @RequestBody LoginRequest body,
                                            HttpServletRequest request) {
        limiter.check(com.enjoyrent.transport.Delegation.current().address(), body.username());
        return ApiResponse.success(logins.login(body));
    }

    /**
     * 使用请求体中的刷新凭证换取新的双Token，不要求有效的Access Token。
     *
     * @param body 经过必填和长度校验的刷新凭证请求
     * @return 新双Token及当前用户信息
     */
    @PostMapping("/api/auth/refresh")
    public ApiResponse<TokenResponse> refresh(
            @Valid @RequestBody RefreshTokenRequest body) {
        return ApiResponse.success(logins.refresh(body.refreshToken()));
    }

    /**
     * 按请求体中的刷新凭证撤销当前登录；已失效凭证允许重复退出，客户端随后清理本地Token。
     *
     * @param body 经过参数校验的刷新凭证请求
     * @return 不含业务数据的成功响应
     */
    @PostMapping("/api/auth/logout")
    public ApiResponse<Void> logout(@Valid @RequestBody RefreshTokenRequest body) {
        try {
            logins.logout(body.refreshToken());
        } catch (AuthException ignored) {
            // 已失效的刷新凭证也允许幂等退出。
        }
        return ApiResponse.success();
    }

    /**
     * 读取当前认证JWT中的用户ID，查询并返回账号的最新公开信息。
     *
     * @param jwt Spring Security验证后提供的访问Token
     * @return 当前用户ID、用户名与最新角色
     */
    @GetMapping("/api/me")
    public ApiResponse<CurrentUserResponse> me(@AuthenticationPrincipal Jwt jwt) {
        var actor = com.enjoyrent.transport.Delegation.current().actor();
        return ApiResponse.success(new CurrentUserResponse(actor.id(), actor.username(), actor.roles()));
    }
}
