package com.enjoyrent.infrastructure.file.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/**
 * 文件元数据的持久化实体，对应file_object表，记录上传者、存储键、展示信息、内容哈希、用途、访问分类及状态。
 * 用于Mapper和文件服务之间传递数据库记录，图片二进制内容由独立的FileStorage组件保存。
 */
@Getter
@Setter
@TableName("file_object")
public class FileObject {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    @TableField("uploader_user_id")
    private Long uploaderUserId;
    @TableField("storage_key")
    private String storageKey;
    @TableField("original_filename")
    private String originalFilename;
    @TableField("media_type")
    private String mediaType;
    @TableField("size_bytes")
    private Long sizeBytes;
    private String sha256;
    private String visibility;
    private String purpose;
    private String status;
    @TableField(value = "created_at", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Instant createdAt;
    @TableField(value = "updated_at", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Instant updatedAt;
}
