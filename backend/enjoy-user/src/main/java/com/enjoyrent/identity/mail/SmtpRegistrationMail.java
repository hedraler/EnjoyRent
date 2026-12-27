package com.enjoyrent.identity.mail;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class SmtpRegistrationMail implements RegistrationMail {
    private final Environment config;

    SmtpRegistrationMail(Environment config) { this.config=config; }
    private String required(String key) {
        String value=config.getProperty(key);
        if(value==null || value.isBlank())throw unavailable();
        return value;
    }
    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"邮件服务未配置或发送失败，请稍后再试");
    }
    @Override
    public void deliver(String address, String code) {
        try {
            String host=required("SMTP_HOST");
            String mode=required("SMTP_TLS_MODE").toUpperCase(Locale.ROOT);
            boolean local="LOCAL".equals(mode) && host.equals("127.0.0.1") && address.endsWith("@example.invalid");
            if(!local && !Set.of("STARTTLS","SSL").contains(mode))throw unavailable();
            JavaMailSenderImpl sender=new JavaMailSenderImpl();
            sender.setHost(host);
            sender.setPort(Integer.parseInt(required("SMTP_PORT")));
            sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
            Properties p=sender.getJavaMailProperties();
            for(String setting: List.of("connectiontimeout","timeout","writetimeout"))
                p.setProperty("mail.smtp."+setting,"4500");
            if (!local) {
                sender.setUsername(required("SMTP_USERNAME"));
                sender.setPassword(required("SMTP_PASSWORD"));
                p.setProperty("mail.smtp.auth","true");
                p.setProperty("mail.smtp.ssl.checkserveridentity","true");
                p.setProperty("mail.smtp.ssl.enable",String.valueOf(mode.equals("SSL")));
                p.setProperty("mail.smtp.starttls.enable",String.valueOf(mode.equals("STARTTLS")));
                p.setProperty("mail.smtp.starttls.required",String.valueOf(mode.equals("STARTTLS")));
            }
            SimpleMailMessage message=new SimpleMailMessage();
            message.setFrom(required("SMTP_FROM"));
            message.setTo(address);
            message.setSubject("享租客注册验证");
            message.setText("你的注册验证码是 "+code+"，5 分钟内有效。请勿转发。如非本人操作，请忽略此邮件。");
            sender.send(message);
        } catch(RuntimeException ignored) {
            // SMTP 的错误响应可能含有地址或正文，禁止作为 cause 或日志输出。
            throw unavailable();
        }
    }
}
