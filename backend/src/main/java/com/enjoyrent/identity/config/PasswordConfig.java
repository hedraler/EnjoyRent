package com.enjoyrent.identity.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 密码哈希配置。
 */
@Configuration
public class PasswordConfig {

    /**
     * 将密码编码器注册为 Spring Bean。
     * 使用 BCrypt 默认的计算强度 10，自动生成随机盐。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}