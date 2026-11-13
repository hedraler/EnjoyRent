package com.enjoyrent.identity.exception;

/**
 * 用户名重复时抛出的业务异常。
 * 后续由全局异常处理器转换为 HTTP 409。
 */
public class UsernameAlreadyExistsException extends RuntimeException {

    /**
     * 将账号插入时的用户名唯一冲突包装为业务异常，并保留原始原因供诊断。
     *
     * @param cause 数据库唯一约束冲突的原始异常
     */
    public UsernameAlreadyExistsException(Throwable cause) {
        super("用户名已存在", cause);
    }
}