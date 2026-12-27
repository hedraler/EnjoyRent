package com.enjoyrent.identity.config;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/**
 * JWT签发与验证组件的配置类，负责加载并校验外部提供的RSA密钥，注册JwtEncoder和JwtDecoder。
 * 配置RS256签名算法及签发者、接收方、有效期和访问凭证用途等校验规则，供Token签发服务和安全过滤链使用。
 * 本类只加载已有密钥，不在应用启动时生成密钥；登录撤销和账号状态由后续身份转换器检查。
 */
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class JwtConfig {

    /**
     * 读取PKCS8私钥与X.509公钥PEM文件，检查RSA长度及公私钥是否匹配，并附上密钥标识。
     *
     * @param properties 包含密钥目录与密钥标识的认证配置
     * @return 同时包含公钥和私钥、供本服务签发使用的RSA密钥对象
     * @throws Exception 密钥文件无法读取、格式错误或密钥校验失败
     */
    @Bean
    RSAKey jwtRsaKey(JwtProperties properties) throws Exception {
        Path directory = properties.keyDirectory();
        // 同时支持从项目根或 backend 目录运行；显式绝对路径不做回退。
        if (!directory.isAbsolute() && !Files.isDirectory(directory)
                && Files.isDirectory(Path.of("..").resolve(directory))) {
            directory = Path.of("..").resolve(directory);
        }
        KeyFactory factory = KeyFactory.getInstance("RSA");
        RSAPrivateKey privateKey = (RSAPrivateKey) factory.generatePrivate(
                new PKCS8EncodedKeySpec(readPem(directory.resolve("jwt-private.pem"), "PRIVATE KEY")));
        RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                new X509EncodedKeySpec(readPem(directory.resolve("jwt-public.pem"), "PUBLIC KEY")));
        if (publicKey.getModulus().bitLength() < 2048
                || !privateKey.getModulus().equals(publicKey.getModulus())) {
            throw new IllegalArgumentException("JWT RSA密钥不匹配或长度不足2048位");
        }
        return new RSAKey.Builder(publicKey).privateKey(privateKey).keyID(properties.keyId()).build();
    }

    /**
     * 创建交给Spring管理的NimbusJwtEncoder，使用配置的RSA私钥签发JWT。
     *
     * @param key 本服务加载的RSA公私钥对象
     * @return 供JwtTokenService注入使用的JWT编码器
     */
    @Bean
    JwtEncoder jwtEncoder(RSAKey key) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    /**
     * 创建只接受RS256的JWT解码器，并验证签发者、接收方及必需声明。
     * 签名和时间校验通过后，账号与登录撤销状态仍由后续认证转换器检查。
     *
     * @param key 用于验签的RSA密钥对象
     * @param properties 允许的签发者、接收方等认证配置
     * @return 校验访问JWT的解码器
     * @throws Exception 无法取得有效的RSA公钥
     */
    @Bean
    JwtDecoder jwtDecoder(RSAKey key, JwtProperties properties) throws Exception {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer()),
                jwt -> jwt.getAudience() != null && jwt.getAudience().contains(properties.audience())
                        && jwt.getExpiresAt() != null && jwt.getIssuedAt() != null
                        && jwt.getSubject() != null && jwt.getId() != null
                        && jwt.getClaimAsString("sid") != null
                        && "access".equals(jwt.getClaimAsString("token_use"))
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))
        ));
        return decoder;
    }

    /**
     * 读取PEM文件，移除指定类型的头尾标记和空白，再解码为密钥二进制内容。
     *
     * @param path PEM文件路径
     * @param type PEM标记类型，例如PRIVATE KEY或PUBLIC KEY
     * @return Base64解码后的密钥字节
     * @throws Exception 文件读取或Base64解码失败
     */
    private static byte[] readPem(Path path, String type) throws Exception {
        String pem = Files.readString(path)
                .replace("-----BEGIN " + type + "-----", "")
                .replace("-----END " + type + "-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(pem);
    }
}
