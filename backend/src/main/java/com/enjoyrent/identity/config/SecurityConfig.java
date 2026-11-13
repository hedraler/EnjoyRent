package com.enjoyrent.identity.config;

import com.enjoyrent.common.api.SecurityResponseWriter;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;

/**
 * 配置无HTTP会话的双Token认证：公开登录、刷新等端点，保护业务API并统一认证授权错误。
 * 所有凭证均由客户端显式提交，不使用认证Cookie，因而关闭CSRF校验。
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /** 公开认证端点单独成链，刷新不依赖已经过期的Access Token。 */
    @Bean
    @Order(1)
    SecurityFilterChain authFilterChain(HttpSecurity http, SecurityResponseWriter writer) throws Exception {
        base(http).securityMatcher("/api/auth/**")
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login",
                                "/api/auth/refresh", "/api/auth/logout").permitAll()
                        .anyRequest().denyAll())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) ->
                                writer.error(response, 401, 40101, "请先登录"))
                        .accessDeniedHandler((request, response, exception) ->
                                writer.error(response, 403, 40301, "无权访问")));
        return http.build();
    }

    /** 业务API只接受Authorization中的Bearer JWT。 */
    @Bean
    @Order(2)
    SecurityFilterChain apiFilterChain(HttpSecurity http, JwtUserConverter converter,
            SecurityResponseWriter writer) throws Exception {
        base(http)
                .authorizeHttpRequests(authorize -> authorize
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/health", "/actuator/health",
                                "/actuator/health/infra").permitAll()
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .addFilterBefore(new AuthInfrastructureFilter(writer), BearerTokenAuthenticationFilter.class)
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            writer.error(response, 401, 40101, "登录凭证无效或已过期");
                        })
                        .accessDeniedHandler((request, response, exception) ->
                                writer.error(response, 403, 40301, "无权访问")))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            writer.error(response, 401, 40101, "请先登录");
                        })
                        .accessDeniedHandler((request, response, exception) ->
                                writer.error(response, 403, 40301, "无权访问")));
        return http.build();
    }

    /**
     * 为每条安全过滤链应用共同规则：关闭CSRF、默认登录页、Basic认证、默认退出及请求缓存。
     * 登录身份不保存在HttpSession，业务请求须重新验证Bearer JWT。
     *
     * @param http 当前过滤链的安全配置构建器
     * @return 应用了共同配置的构建器
     * @throws Exception 安全配置构建失败
     */
    private HttpSecurity base(HttpSecurity http) throws Exception {
        // 所有认证凭证均由客户端显式提交，不接受浏览器自动携带的认证Cookie。
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable);
    }
}
