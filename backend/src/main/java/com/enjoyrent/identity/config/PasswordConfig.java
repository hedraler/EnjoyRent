package com.enjoyrent.identity.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 账号密码编码组件的配置类，负责注册BCrypt实现的PasswordEncoder。
 * 为注册服务生成密码哈希、为登录服务验证密码提供统一的密码处理组件。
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