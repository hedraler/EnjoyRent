-- 执行环境：本地 MySQL 8.4，数据库 enjoy_rent
-- 编写日期：2026-11-13
-- 实际执行日期：执行成功后填写

SET SESSION time_zone = '+00:00';

CREATE TABLE file_object (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '文件ID',

    uploader_user_id BIGINT NOT NULL COMMENT '上传用户ID，由登录身份确定',

    storage_key VARCHAR(255)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL COMMENT '后端生成的存储键，不使用用户文件名作为路径',

    original_filename VARCHAR(255) NOT NULL COMMENT '原始文件名，仅用于展示',

    media_type VARCHAR(100)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL COMMENT '后端校验后的文件媒体类型',

    size_bytes BIGINT NOT NULL COMMENT '文件大小，单位字节',

    sha256 CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin
        DEFAULT NULL COMMENT '后端计算的文件内容哈希',

    visibility VARCHAR(16)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'PRIVATE' COMMENT '访问分类：PUBLIC、PRIVATE',

    purpose VARCHAR(32)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL COMMENT '文件用途',

    status VARCHAR(16)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING、READY、FAILED、DELETED',

    created_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',

    updated_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',

    PRIMARY KEY (id),

    UNIQUE KEY uk_file_object_storage_key (storage_key),

    KEY idx_file_object_uploader_purpose (
        uploader_user_id, purpose, created_at, id
    ),

    CONSTRAINT fk_file_object_uploader
        FOREIGN KEY (uploader_user_id) REFERENCES app_user (id),

    CONSTRAINT ck_file_object_size
        CHECK (size_bytes > 0),

    CONSTRAINT ck_file_object_visibility
        CHECK (visibility IN ('PUBLIC', 'PRIVATE')),

    CONSTRAINT ck_file_object_purpose
        CHECK (
            purpose IN (
                'OWNER_IDENTITY',
                'PROPERTY_OWNERSHIP',
                'LEASE_EVIDENCE',
                'PUBLIC_IMAGE'
            )
        ),

    CONSTRAINT ck_file_object_status
        CHECK (status IN ('PENDING', 'READY', 'FAILED', 'DELETED')),

    -- 私有凭证不能被标记为公开文件。
    CONSTRAINT ck_file_object_access
        CHECK (
            (purpose = 'PUBLIC_IMAGE' AND visibility = 'PUBLIC')
            OR
            (
                purpose IN (
                    'OWNER_IDENTITY',
                    'PROPERTY_OWNERSHIP',
                    'LEASE_EVIDENCE'
                )
                AND visibility = 'PRIVATE'
            )
        ),

    -- 文件就绪前，必须完成内容哈希计算。
    CONSTRAINT ck_file_object_ready
        CHECK (status <> 'READY' OR sha256 IS NOT NULL)

) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '文件元数据';