package com.enjoyrent.infrastructure.file.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.nio.file.Path;

/**
 * 文件存储与图片校验的配置载体，负责绑定app.files下的存储根目录、字节上限及图像尺寸和像素限制。
 * 在构造时校验参数，为LocalFileStorage和ImageUploadValidator提供统一的存储与处理边界；存储目录不得映射为公开静态资源。
 */
@ConfigurationProperties("app.files")
public record FileStorageProperties(Path storageRoot, int maxBytes, int maxWidth, int maxHeight, long maxPixels) {
    /** 验证文件服务配置，限制内存解码规模，避免通过配置意外取消安全边界。 */
    public FileStorageProperties {
        if (storageRoot == null || maxBytes <= 0 || maxBytes > 10 * 1024 * 1024
                || maxWidth <= 0 || maxHeight <= 0 || maxPixels <= 0 || maxPixels > 20_000_000) {
            throw new IllegalArgumentException("文件存储配置不合法");
        }
    }
}
