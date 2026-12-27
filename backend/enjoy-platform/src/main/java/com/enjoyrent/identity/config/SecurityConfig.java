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

import com.enjoyrent.transport.*;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;

@Configuration
@EnableWebSecurity
public class SecurityConfig {
    @Bean
    ServiceDirectory directory(@Value("${MS_ENV}") String env, @Value("${ms.service}") String name,
                              @Value("${MS_KEY_DIR}") Path directory) {
        return new ServiceDirectory(env,name,directory);
    }

    @Bean
    Trust trust(ServiceDirectory directory) throws Exception { return new Trust(directory); }

    @Bean
    SecurityFilterChain apiFilterChain(HttpSecurity http, Trust trust, SecurityResponseWriter writer) throws Exception {
        base(http)
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login",
                                "/api/auth/refresh", "/api/auth/logout","/api/auth/register/email-code").permitAll()
                        .requestMatchers("/internal/**").permitAll()
                        .requestMatchers(HttpMethod.GET,"/api/coupon-campaigns").permitAll()
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/health", "/actuator/health",
                                "/actuator/health/infra", "/actuator/health/readiness").permitAll()
                        // 浏览器握手后由第一条AUTH消息验证访问凭证，业务消息仍须逐次授权。
                        .requestMatchers(HttpMethod.GET, "/ws/conversations").permitAll()
                        // 公开图片可匿名获取；私有文件仍由FileService逐次校验归属。
                        .requestMatchers(HttpMethod.GET, "/api/files/*/content").permitAll()
                        .requestMatchers(HttpMethod.HEAD, "/api/files/*/content").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/properties", "/api/properties/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/properties/*/availability", "/api/properties/*/coupons").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/properties/*/units/*", "/api/properties/*/units/*/posts").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/properties/*/social", "/api/properties/*/comments").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/posts", "/api/posts/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/posts/*/comments", "/api/posts/*/social", "/api/users/*/profile", "/api/users/*/posts").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/users/*/home", "/api/users/*/home/posts").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/discovery/posts", "/api/discovery/location/status").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/discovery/location").permitAll()
                        .requestMatchers("/api/creator/**").hasRole("CREATOR")
                        .requestMatchers("/api/owner/**").hasRole("OWNER")
                        .requestMatchers("/api/demo/wallet/**").hasRole("OWNER")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .addFilterBefore(new DelegationFilter(trust, writer), BearerTokenAuthenticationFilter.class)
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
