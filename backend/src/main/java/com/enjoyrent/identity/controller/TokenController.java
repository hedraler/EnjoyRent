package com.enjoyrent.identity.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.identity.dto.*;
import com.enjoyrent.identity.exception.AuthException;
import com.enjoyrent.identity.service.LoginRateLimiter;
import com.enjoyrent.identity.service.TokenLoginService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/**
 * 双Token认证控制器，提供登录、刷新、退出和当前用户查询接口。
 * 负责校验请求参数、在登录前检查请求频率，并调用TokenLoginService处理认证业务，使用禁止缓存的统一响应返回结果。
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
     * @param body 经过参数校验的用户名与密码
     * @param request 用于取得实际连接IP的HTTP请求
     * @return 不可缓存的Access Token、Refresh Token及用户信息
     */
    @PostMapping("/api/auth/login")
    public ResponseEntity<ApiResponse<TokenResponse>> login(@Valid @RequestBody LoginRequest body,
            HttpServletRequest request) {
        limiter.check(request.getRemoteAddr(), body.username());
        return noStore(logins.login(body));
    }

    /**
     * 使用请求体中的刷新凭证换取新的双Token，不要求有效的Access Token。
     *
     * @param body 经过必填和长度校验的刷新凭证请求
     * @return 不可缓存的新双Token及当前用户信息
     */
    @PostMapping("/api/auth/refresh")
    public ResponseEntity<ApiResponse<TokenResponse>> refresh(
            @Valid @RequestBody RefreshTokenRequest body) {
        return noStore(logins.refresh(body.refreshToken()));
    }

    /**
     * 按请求体中的刷新凭证撤销当前登录；已失效凭证允许重复退出，客户端随后清理本地Token。
     *
     * @param body 经过参数校验的刷新凭证请求
     * @return 不含业务数据的成功响应
     */
    @PostMapping("/api/auth/logout")
    public ResponseEntity<ApiResponse<Void>> logout(@Valid @RequestBody RefreshTokenRequest body) {
        try {
            logins.logout(body.refreshToken());
        } catch (AuthException ignored) {
            // 已失效的刷新凭证也允许幂等退出。
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success());
    }

    /**
     * 读取当前认证JWT中的用户ID，查询并返回账号的最新公开信息。
     *
     * @param jwt Spring Security验证后提供的访问Token
     * @return 当前用户ID、用户名与最新角色
     */
    @GetMapping("/api/me")
    public ResponseEntity<ApiResponse<CurrentUserResponse>> me(@AuthenticationPrincipal Jwt jwt) {
        return noStore(logins.currentUser(Long.parseLong(jwt.getSubject())));
    }

    /**
     * 将业务结果包装成统一成功响应，并设置Cache-Control为no-store，避免缓存认证数据。
     *
     * @param data 要返回的业务数据
     * @param <T> 业务数据类型
     * @return HTTP 200及不可缓存的统一响应
     */
    private <T> ResponseEntity<ApiResponse<T>> noStore(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(data));
    }
}
