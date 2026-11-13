package com.enjoyrent.identity.service;

import com.enjoyrent.identity.config.JwtProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 访问JWT签发服务：组织用户ID、登录标识、签发时间和有效期等声明，使用RSA私钥签名。
 * 刷新凭证由TokenLoginService单独生成，退出状态由Redis登录记录控制。
 */
@Service
@RequiredArgsConstructor
public class JwtTokenService {
    private final JwtEncoder encoder;
    private final JwtProperties properties;

    /**
     * 为指定用户和登录记录签发一枚RS256访问JWT；每次产生新的jti，同一次登录保持相同sid。
     *
     * @param userId 当前用户的数据库ID
     * @param sid 本次登录的唯一标识，用于查询Redis中的撤销状态
     * @return 包含已签名Token字符串、头部与声明的Jwt对象
     * @throws org.springframework.security.oauth2.jwt.JwtEncodingException 密钥选择或签名失败
     */
    public Jwt issue(long userId, String sid) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.issuer()).audience(List.of(properties.audience()))
                .subject(Long.toString(userId)).id(UUID.randomUUID().toString())
                .issuedAt(now).expiresAt(now.plus(properties.accessTtl()))
                .claim("sid", sid).claim("token_use", "access").build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256)
                .keyId(properties.keyId()).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims));
    }
}
