package com.enjoyrent.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 业务接口的统一响应载体，承载业务状态码、结果说明和返回数据。
 * 供控制器及错误处理组件构造一致的JSON响应，HTTP状态由响应写出方另行设置。
 * 固定输出全部三个字段，没有业务数据时仍返回data为null。
 *
 * @param code    业务状态码，0表示成功
 * @param message 结果说明
 * @param data    返回数据
 * @param <T>     返回数据的类型
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ApiResponse<T>(
        int code,
        String message,
        T data
) {

    /**
     * 成功，并返回数据。
     */
    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(0, "成功", data);
    }

    /**
     * 成功，无返回数据。
     * 例如某些更新操作完成后，无需返回业务对象。
     */
    public static ApiResponse<Void> success() {
        return new ApiResponse<>(0, "成功", null);
    }

    /**
     * 失败响应。
     * HTTP状态码由Controller或全局异常处理器负责设置。
     */
    public static <T> ApiResponse<T> failure(int code, String message) {
        return new ApiResponse<>(code, message, null);
    }
}
