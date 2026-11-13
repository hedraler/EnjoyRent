package com.enjoyrent.identity.config;

import com.enjoyrent.common.api.SecurityResponseWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 认证依赖数据库或Redis不可用时拒绝放行，并返回503而不是误报密码错误。 */
@RequiredArgsConstructor
final class AuthInfrastructureFilter extends OncePerRequestFilter {
    private final SecurityResponseWriter writer;

    /**
     * 继续执行后续过滤链，捕获认证过程中的数据库或Redis异常并返回HTTP 503。
     * 响应已经提交时继续向外抛出异常，避免再次改写已发送的响应。
     *
     * @param request 当前HTTP请求
     * @param response 当前HTTP响应
     * @param filterChain 后续过滤器与请求处理链
     * @throws ServletException 后续过滤链产生Servlet异常
     * @throws IOException 过滤链或错误响应写出失败
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        try {
            filterChain.doFilter(request, response);
        } catch (DataAccessException exception) {
            if (response.isCommitted()) {
                throw exception;
            }
            writer.error(response, 503, 50301, "服务暂不可用，请稍后重试");
        }
    }
}
