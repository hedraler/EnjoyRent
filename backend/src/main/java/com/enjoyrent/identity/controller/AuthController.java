package com.enjoyrent.identity.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.identity.dto.RegisterRequest;
import com.enjoyrent.identity.dto.RegisterResponse;
import com.enjoyrent.identity.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 账号注册控制器，负责接收和校验注册请求，调用AuthService创建账号并返回统一响应。
 * 注册成功使用HTTP 201，不自动登录；登录、刷新和退出接口由TokenController提供。
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /**
     * 注册账号，成功后返回201，不自动登录。
     */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<RegisterResponse> register(
            @Valid @RequestBody RegisterRequest request
    ) {
        RegisterResponse response = authService.register(request);
        return ApiResponse.success(response);
    }
}