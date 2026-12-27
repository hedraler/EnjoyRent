package com.enjoyrent.identity.exception;

/**
 * 账号注册时用户名已存在的业务异常，负责将数据库唯一约束冲突表达为明确的注册失败原因。
 * 保留原始异常供内部诊断，由GlobalExceptionHandler转换为HTTP 409响应。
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