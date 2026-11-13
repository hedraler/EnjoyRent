package com.enjoyrent.identity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;

/** 密钥由部署环境提供，应用启动时不自动重建。 */
@ConfigurationProperties("app.auth")
public record JwtProperties(
        String issuer, String audience, String keyId, Path keyDirectory,
        Duration accessTtl, Duration refreshTtl, String redisNamespace
) {
    /**
     * 在绑定认证配置时校验必要字段与有效期，要求刷新有效期长于访问有效期。
     *
     * @throws IllegalArgumentException 必要配置为空，或有效期不合法
     */
    public JwtProperties {
        if (issuer == null || issuer.isBlank() || audience == null || audience.isBlank()
                || keyId == null || keyId.isBlank() || keyDirectory == null
                || redisNamespace == null || redisNamespace.isBlank()
                || accessTtl == null || accessTtl.isNegative() || accessTtl.isZero()
                || refreshTtl == null || refreshTtl.compareTo(accessTtl) <= 0) {
            throw new IllegalArgumentException("JWT配置不完整或有效期不合法");
        }
    }
}
