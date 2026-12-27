package com.enjoyrent.infrastructure.file.dto;

import com.enjoyrent.infrastructure.file.model.FileObject;

/**
 * 文件接口的响应数据，承载文件ID、展示文件名、媒体类型、大小、用途、访问分类、状态和内容地址。
 * 负责将FileObject转换为客户端可见的信息，不暴露物理目录、内部存储键、哈希或私有材料内容。
 */
public record FileResponse(Long id, String originalFilename, String mediaType, long sizeBytes,
                           String purpose, String visibility, String status, String contentUrl) {
    /** 将文件实体转换为安全响应，内容地址始终指向受控读取接口。 */
    public static FileResponse from(FileObject file) {
        return new FileResponse(file.getId(), file.getOriginalFilename(), file.getMediaType(),
                file.getSizeBytes(), file.getPurpose(), file.getVisibility(), file.getStatus(),
                "/api/files/" + file.getId() + "/content");
    }
}
