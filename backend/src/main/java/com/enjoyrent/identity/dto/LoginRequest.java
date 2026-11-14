package com.enjoyrent.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 账号登录的请求数据，负责承载用户名和明文密码，并声明必填及长度校验规则。
 * 供TokenLoginService验证本次登录使用，字符串展示会隐藏密码。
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
