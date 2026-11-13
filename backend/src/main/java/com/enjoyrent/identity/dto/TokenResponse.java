package com.enjoyrent.identity.dto;

/** 两个Token均通过JSON返回，客户端主动保存并携带 */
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
