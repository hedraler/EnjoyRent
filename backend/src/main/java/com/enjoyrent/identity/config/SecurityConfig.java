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
 * HTTP接口的安全配置类，负责创建认证端点和业务接口两条安全过滤链。
 * 配置接口访问权限、Bearer JWT认证、自定义基础设施过滤器以及统一的认证授权错误响应。
 * 登录身份不保存在HttpSession中；所有认证凭证由客户端显式提交，不使用认证Cookie，因此关闭CSRF校验。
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
