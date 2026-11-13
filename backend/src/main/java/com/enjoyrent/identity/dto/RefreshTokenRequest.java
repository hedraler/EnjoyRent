package com.enjoyrent.identity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 刷新和退出均由客户端显式提交刷新凭证 */
public record RefreshTokenRequest(
        @NotBlank(message = "刷新凭证不能为空")
        @Size(max = 256, message = "刷新凭证长度不合法")
        String refreshToken
) {
    /**
     * 生成隐藏刷新凭证的请求摘要，避免刷新或退出请求对象泄露Token。
     *
     * @return 只包含刷新凭证掩码的字符串
     */
    @Override
    public String toString() {
        return "RefreshTokenRequest[refreshToken=***]";
    }
}
