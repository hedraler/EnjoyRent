package com.enjoyrent.owner.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.HexFormat;
import java.util.Locale;

/** 已核实证件的摘要组件，使用独立HMAC密钥产生稳定且不能靠无密钥枚举比对的身份摘要。只支持本阶段大陆18位身份证号码的格式，真实性由管理员核验材料。 */
@Component
public class OwnerIdentityHasher {
    private final byte[] key;

    /** 加载预先提供的独立密钥，不生成或输出密钥；相对路径支持从backend启动。 */
    public OwnerIdentityHasher(@Value("${app.owner.identity-key-file}") String configured) throws java.io.IOException {
        Path path = Path.of(configured);
        if (!path.isAbsolute() && !Files.exists(path) && Files.exists(Path.of("..").resolve(path))) path = Path.of("..").resolve(path);
        key = Files.readAllBytes(path);
        if (key.length != 32) throw new IllegalArgumentException("产权人身份摘要密钥必须为32字节");
    }

    /** 对经管理员核实的号码规范化后计算HMAC，不保留或输出原始号码。 */
    public String hash(String number) {
        String normalized = number == null ? "" : number.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[0-9]{17}[0-9X]")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "通过审核时请填写已核实的18位身份证号码");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("CN_ID:" + normalized).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException("身份摘要组件不可用", exception);
        }
    }
}
