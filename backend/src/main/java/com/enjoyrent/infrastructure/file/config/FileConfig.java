package com.enjoyrent.infrastructure.file.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 文件模块的配置类，负责启用FileStorageProperties的配置绑定并将其注册到Spring容器。
 * 让图片校验器和本地存储组件能够注入统一的文件配置。
 */
@Configuration
@EnableConfigurationProperties(FileStorageProperties.class)
public class FileConfig {
}
