package com.enjoyrent.identity.exception;



/**
 * 认证业务异常，负责携带登录或刷新失败的业务错误码及可公开的提示信息。
 * 由GlobalExceptionHandler转换为HTTP 401响应，提示中不得包含密码、Token或底层异常详情。
 */
public class AuthException extends RuntimeException {
    private final int code;
    public int getCode() { return code; }

    /**
     * 创建携带业务错误码和固定提示的认证异常，供全局异常处理器转换为HTTP 401。
     *
     * @param code 项目定义的认证错误码
     * @param message 可向客户端展示的错误提示，不应包含凭证
     */
    public AuthException(int code, String message) {
        super(message);
        this.code = code;
    }
}
