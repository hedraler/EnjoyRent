package com.enjoyrent.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 登录接口请求体，接收用户名和密码并限制输入长度；密码不参与对象的字符串展示。
 *
 * @param username 登录用户名
 * @param password 用户输入的明文密码，仅用于本次验证
 */
public record LoginRequest(
        @NotBlank @Size(max = 32) String username,
        @NotBlank @Size(max = 64) String password
) {
    /**
     * 生成隐藏明文密码的请求摘要，避免打印对象时直接泄露登录密码。
     *
     * @return 包含用户名和密码掩码的字符串
     */
    @Override
    public String toString() {
        return "LoginRequest[username=" + username + ", password=***]";
    }
}
