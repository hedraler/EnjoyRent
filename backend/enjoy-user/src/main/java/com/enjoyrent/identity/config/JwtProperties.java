package com.enjoyrent.identity.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;

/**
 * JWT认证配置载体，负责绑定并校验app.auth下的签发者、接收方、密钥、Token有效期和Redis命名空间参数。
 * 为密钥加载、Token签发、登录状态存储和登录限流提供统一配置；密钥文件由运行环境预先提供。
 */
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
