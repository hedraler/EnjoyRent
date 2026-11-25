package com.enjoyrent.common.api;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/**
 * 安全过滤链的错误响应写出器，供认证、授权及基础设施异常处理使用。
 * 负责设置HTTP状态和UTF-8编码，并将业务错误码和提示写成ApiResponse格式的JSON。
 */
@Component
@RequiredArgsConstructor
public class SecurityResponseWriter {
    private final ObjectMapper mapper;

    /**
     * 将安全过滤链中的错误写成UTF-8 JSON，保留调用方指定的HTTP状态和业务错误码。
     *
     * @param response 当前请求的响应对象
     * @param status HTTP状态码
     * @param code 项目业务错误码
     * @param message 可向客户端展示的错误说明
     * @throws IOException 响应内容写出失败
     */
    public void error(HttpServletResponse response, int status, int code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(mapper.writeValueAsString(ApiResponse.failure(code, message)));
    }
}
