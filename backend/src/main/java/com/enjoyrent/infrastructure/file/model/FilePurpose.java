package com.enjoyrent.infrastructure.file.model;

/**
 * 文件业务用途枚举，定义身份证明、产权材料、成交凭证和公开图片等用途。
 * 负责为每种用途关联固定的FileVisibility，供上传服务确定访问分类，防止客户端将私有材料自行设为公开。
 */
public enum FilePurpose {
    OWNER_IDENTITY(FileVisibility.PRIVATE),
    PROPERTY_OWNERSHIP(FileVisibility.PRIVATE),
    LEASE_EVIDENCE(FileVisibility.PRIVATE),
    PUBLIC_IMAGE(FileVisibility.PUBLIC);

    private final FileVisibility visibility;

    /** 为固定用途关联其服务端访问分类。 */
    FilePurpose(FileVisibility visibility) {
        this.visibility = visibility;
    }

    /** 返回该用途必须使用的访问分类。 */
    public FileVisibility visibility() {
        return visibility;
    }
}
