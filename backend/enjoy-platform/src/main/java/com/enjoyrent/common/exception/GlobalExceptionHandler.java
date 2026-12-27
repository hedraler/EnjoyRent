package com.enjoyrent.common.exception;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.identity.exception.UsernameAlreadyExistsException;
import com.enjoyrent.identity.exception.AuthException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.dao.DataAccessException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.HttpMediaTypeNotSupportedException;

/**
 * MVC层的全局异常处理器，负责将参数校验、请求解析、已知业务及数据访问异常转换为统一错误响应。
 * 按异常类型设置HTTP状态和业务错误码，避免向客户端暴露密码等输入值或底层异常详情；安全过滤链的错误由其专用处理器处理。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 将并发唯一约束冲突统一转换为409，避免暴露数据库键或材料信息。 */
    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiResponse<Void> handleConcurrentConflict(org.springframework.dao.DuplicateKeyException exception) {
        return ApiResponse.failure(40901, "记录已变化或重复提交，请刷新后重试");
    }

    /** 将缺少文件、缺少用途及非法枚举或路径参数统一转换为HTTP 400，不回显用户输入。 */
    @ExceptionHandler({MissingServletRequestPartException.class, MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleFileParameters(Exception exception) {
        return ApiResponse.failure(40001, "请求参数不合法");
    }

    /** 处理Servlet在进入控制器前发现的multipart请求大小超限。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    public ApiResponse<Void> handleUploadLimit(MaxUploadSizeExceededException exception) {
        return ApiResponse.failure(41301, "上传文件或请求体超过大小限制");
    }

    /** 将缺失boundary等无法解析的multipart请求转换为固定参数错误，不暴露解析器细节。 */
    @ExceptionHandler(MultipartException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ApiResponse<Void> handleMultipart(MultipartException exception) {
        return ApiResponse.failure(40001, "上传请求格式不合法");
    }

    /** 请求Content-Type不符合接口要求时返回统一HTTP 415响应。 */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    @ResponseStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE)
    public ApiResponse<Void> handleUnsupportedContentType(HttpMediaTypeNotSupportedException exception) {
        return ApiResponse.failure(41501, "请求内容类型不受支持");
    }

    /**
     * 将登录或刷新凭证异常转换为HTTP 401统一响应。
     *
     * @param exception 包含固定业务错误码与提示的认证异常
     * @return HTTP 401及不含敏感凭证的错误响应
     */
    @ExceptionHandler(AuthException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public ApiResponse<Void> handleAuth(AuthException exception) {
        return ApiResponse.failure(exception.getCode(), exception.getMessage());
    }

    /**
     * 保留业务显式指定的HTTP状态，并生成对应的统一业务错误码。
     *
     * @param exception 指定了HTTP状态与错误原因的异常
     * @param response 用于设置异常指定的HTTP状态
     * @return 统一格式的错误响应体
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ApiResponse<Void> handleStatus(ResponseStatusException exception, HttpServletResponse response) {
        int status = exception.getStatusCode().value();
        response.setStatus(status);
        return ApiResponse.failure(status * 100 + 1, exception.getReason());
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
        Throwable cause = exception.getMostSpecificCause();
        String state=cause instanceof java.sql.SQLException sql ? sql.getSQLState()+"/"+sql.getErrorCode() : "-";
        String origin=java.util.Arrays.stream(exception.getStackTrace())
                .filter(x->x.getClassName().startsWith("com.enjoyrent.")).findFirst()
                .map(StackTraceElement::toString).orElse("mapper");
        org.slf4j.LoggerFactory.getLogger(getClass()).warn("Data failure={} state={} origin={}",
                cause.getClass().getSimpleName(),state,origin);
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
