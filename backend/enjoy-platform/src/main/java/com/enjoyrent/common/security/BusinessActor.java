package com.enjoyrent.common.security;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;
import java.util.Set;
import java.util.stream.Collectors;

/** 业务操作身份，承载经安全链验证的用户ID与当前角色。为业务服务提供登录及角色检查，不接受客户端自行声明身份。 */
public record BusinessActor(long userId, Set<String> roles) {
    /** 从已认证JWT提取身份，拒绝匿名请求或其他认证类型。 */
    public static BusinessActor from(Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        return new BusinessActor(Long.parseLong(jwt.getToken().getSubject()), authentication.getAuthorities().stream()
                .map(authority -> authority.getAuthority()).collect(Collectors.toUnmodifiableSet()));
    }

    /** 要求当前身份具备指定角色，角色编码不包含ROLE_前缀。 */
    public void require(String role) {
        if (userId <= 0 || !roles.contains("ROLE_" + role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问");
        }
    }
}
