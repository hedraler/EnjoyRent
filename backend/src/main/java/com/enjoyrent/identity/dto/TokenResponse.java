package com.enjoyrent.identity.dto;

/**
 * 登录和刷新成功的响应数据，承载Access Token、Refresh Token、凭证类型、访问有效期及当前用户信息。
 * 供认证控制器通过JSON将双Token交给客户端保存和使用，字符串展示会隐藏两种凭证。
 */
public record TokenResponse(String accessToken, String refreshToken, String tokenType, long expiresIn, CurrentUserResponse user) {
    /**
     * 生成同时隐藏访问和刷新凭证的响应摘要，避免日志直接包含双Token。
     *
     * @return 不含任何明文Token的响应摘要
     */
    @Override
    public String toString() {
        return "TokenResponse[accessToken=***, refreshToken=***, tokenType=" + tokenType + "]";
    }
}
