package com.enjoyrent.common.api;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/** Security过滤器和MVC共享ApiResponse格式，不拼接JSON。 */
@Component
@RequiredArgsConstructor
public class SecurityResponseWriter {
    private final ObjectMapper mapper;

    /**
     * 将安全过滤链中的错误写入HTTP响应，统一状态码、UTF-8 JSON格式及禁止缓存的响应头。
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
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write(mapper.writeValueAsString(ApiResponse.failure(code, message)));
    }
}
