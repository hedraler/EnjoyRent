package com.enjoyrent.common.exception;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.identity.exception.UsernameAlreadyExistsException;
import com.enjoyrent.identity.exception.AuthException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 统一处理 MVC 请求过程中的已知异常。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 将登录或刷新凭证异常转换为HTTP 401统一响应，并禁止缓存认证错误。
     *
     * @param exception 包含固定业务错误码与提示的认证异常
     * @return HTTP 401及不含敏感凭证的错误响应
     */
    @ExceptionHandler(AuthException.class)
    public ResponseEntity<ApiResponse<Void>> handleAuth(AuthException exception) {
        return ResponseEntity.status(401).header("Cache-Control", "no-store")
                .body(ApiResponse.failure(exception.getCode(), exception.getMessage()));
    }

    /**
     * 保留业务显式指定的HTTP状态，并生成对应的统一业务错误码。
     *
     * @param exception 指定了HTTP状态与错误原因的异常
     * @return 使用原HTTP状态的统一错误响应
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleStatus(ResponseStatusException exception) {
        int status = exception.getStatusCode().value();
        return ResponseEntity.status(status)
                .body(ApiResponse.failure(status * 100 + 1, exception.getReason()));
    }

    /**
     * 将数据库或Redis访问异常转换为服务暂不可用提示，不向客户端暴露连接和底层异常详情。
     *
     * @param exception 数据访问异常
     * @return 配合@ResponseStatus返回HTTP 503的统一响应
     */
    @ExceptionHandler(DataAccessException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public ApiResponse<Void> handleInfrastructure(DataAccessException exception) {
        return ApiResponse.failure(50301, "服务暂不可用，请稍后重试");
    }

    /**
     * 用户名唯一约束冲突。
     */
    @ExceptionHandler(UsernameAlreadyExistsException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiResponse<Void> handleUsernameAlreadyExists(
            UsernameAlreadyExistsException exception
    ) {
        return ApiResponse.failure(40901, "用户名已存在");
    }

    /**
     * 请求 DTO 未通过 @Valid 参数校验。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleValidation(
            MethodArgumentNotValidException exception
    ) {
        // 不返回校验异常原文，避免包含密码等输入值。
        return ApiResponse.failure(40001, "请求参数不合法");
    }

    /**
     * JSON 格式错误、字段类型无法转换或缺少请求体。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleUnreadableMessage(
            HttpMessageNotReadableException exception
    ) {
        return ApiResponse.failure(40001, "请求参数不合法");
    }
}
