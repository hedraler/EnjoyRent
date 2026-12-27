package com.enjoyrent.identity.config;

import com.enjoyrent.identity.service.JwtTokenService;
import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.*;

import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/**
 * JWT配置与签发服务的独立测试，负责验证真实RS256签名、声明内容和无效凭证拒绝规则。
 * 使用测试生成的RSA密钥直接构造编码器及解码器，不启动Spring后端或连接中间件。
 */
class JwtConfigTest {
    private JwtEncoder encoder;
    private JwtDecoder decoder;
    private JwtProperties properties;

    /**
     * 为每个测试生成独立RSA密钥，创建使用固定签发者和接收方的编码器与解码器。
     *
     * @throws Exception RSA密钥生成或解码器初始化失败
     */
    @BeforeEach
    void setup() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var key = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate()).keyID("test").build();
        properties = new JwtProperties("issuer", "audience", "test", Path.of("unused"),
                Duration.ofMinutes(15), Duration.ofDays(7), "test");
        JwtConfig config = new JwtConfig();
        encoder = config.jwtEncoder(key);
        decoder = config.jwtDecoder(key, properties);
    }

    /**
     * 验证真实RS256签名可被解码器验证，用户和登录声明正确且不包含密码字段。
     */
    @Test
    void issuesAndVerifiesAccessToken() {
        Jwt signed = new JwtTokenService(encoder, properties).issue(42, "login-id");
        Jwt verified = decoder.decode(signed.getTokenValue());
        assertThat(verified.getSubject()).isEqualTo("42");
        assertThat(verified.getClaimAsString("sid")).isEqualTo("login-id");
        assertThat(verified.getHeaders().get("alg")).isEqualTo("RS256");
        assertThat(verified.getClaims()).doesNotContainKeys("password", "passwordHash");
    }

    /**
     * 篡改JWT签名字节，验证解码器拒绝被修改的凭证。
     */
    @Test
    void rejectsTamperedSignature() {
        String token = new JwtTokenService(encoder, properties).issue(42, "sid").getTokenValue();
        String[] parts = token.split("\\.");
        char replacement = parts[2].charAt(0) == 'A' ? 'B' : 'A';
        String bad = parts[0] + "." + parts[1] + "." + replacement + parts[2].substring(1);
        assertThatThrownBy(() -> decoder.decode(bad)).isInstanceOf(JwtException.class);
    }

    /**
     * 验证错误签发者、错误或缺失接收方、过期以及错误用途的JWT均被拒绝。
     */
    @Test
    void rejectsWrongIssuerAudienceExpiredAndRefreshPurpose() {
        assertInvalid("other", "audience", Instant.now().plusSeconds(300), "access");
        assertInvalid("issuer", "other", Instant.now().plusSeconds(300), "access");
        assertInvalid("issuer", "audience", Instant.now().minusSeconds(120), "access");
        assertInvalid("issuer", "audience", Instant.now().plusSeconds(300), "refresh");
        var noAudience = JwtClaimsSet.builder().issuer("issuer").subject("42").id("jti")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300))
                .claim("sid", "sid").claim("token_use", "access").build();
        String missingAudience = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId("test").build(), noAudience)).getTokenValue();
        assertThatThrownBy(() -> decoder.decode(missingAudience)).isInstanceOf(JwtException.class);
    }

    /**
     * 签发带指定声明的JWT，并断言当前解码器将其判定为无效。
     *
     * @param issuer 待测试的签发者
     * @param audience 待测试的接收方
     * @param expires 待测试的过期时间
     * @param purpose 待测试的Token用途
     */
    private void assertInvalid(String issuer, String audience, Instant expires, String purpose) {
        var claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                .subject("42").id("jti").issuedAt(Instant.now().minusSeconds(600))
                .expiresAt(expires).claim("sid", "sid").claim("token_use", purpose).build();
        String signed = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId("test").build(), claims)).getTokenValue();
        assertThatThrownBy(() -> decoder.decode(signed)).isInstanceOf(JwtException.class);
    }
}
