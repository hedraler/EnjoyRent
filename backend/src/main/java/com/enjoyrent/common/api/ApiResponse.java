package com.enjoyrent.common.api;

/**
 * 统一业务接口响应。
 *
 * @param code    业务状态码，0表示成功
 * @param message 结果说明
 * @param data    返回数据
 * @param <T>     返回数据的类型
 */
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
