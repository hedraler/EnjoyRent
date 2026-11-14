package com.enjoyrent.identity.config;

import com.enjoyrent.identity.mapper.AppUserMapper;
import com.enjoyrent.identity.mapper.UserRoleMapper;
import com.enjoyrent.identity.model.AppUser;
import com.enjoyrent.identity.service.LoginSessionStore;
import lombok.RequiredArgsConstructor;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * JWT身份转换器，负责将已经验签并通过声明校验的JWT转换为Spring Security认证对象。
 * 结合Redis登录记录检查撤销状态，查询数据库中的最新账号状态和角色，为后续接口授权提供当前用户身份与权限。
 */
@Component
@RequiredArgsConstructor
public class JwtUserConverter implements Converter<Jwt, AbstractAuthenticationToken> {
    private final LoginSessionStore sessions;
    private final AppUserMapper users;
    private final UserRoleMapper roles;

    /**
     * 将已验签的JWT转换为认证对象，同时检查Redis中的登录归属以及数据库最新账号状态、角色。
     *
     * @param jwt 经过JwtDecoder签名与声明校验的访问Token
     * @return 携带当前角色权限和用户名的认证对象
     * @throws InvalidBearerTokenException 用户标识无效、登录已撤销或账号不可用
     * @throws org.springframework.dao.DataAccessException Redis或数据库暂不可用
     */
    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        long userId;
        try {
            userId = Long.parseLong(jwt.getSubject());
        } catch (NumberFormatException exception) {
            throw new InvalidBearerTokenException("无效的用户标识");
        }
        if (!sessions.active(jwt.getClaimAsString("sid"), userId)) {
            throw new InvalidBearerTokenException("登录已失效");
        }
        AppUser user = users.selectById(userId);
        if (user == null || !Boolean.TRUE.equals(user.getEnabled())) {
            throw new InvalidBearerTokenException("登录已失效");
        }
        var authorities = roles.findRoles(userId).stream()
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList();
        return new JwtAuthenticationToken(jwt, authorities, user.getUsername());
    }
}
