package com.enjoyrent.infrastructure.file.model;

/**
 * 文件生命周期状态枚举，定义处理中、就绪、失败和已删除四种状态。
 * 为元数据状态更新及文件读取检查提供统一标识，文件服务只允许读取READY状态的文件。
 */
public enum FileStatus {
    PENDING, READY, FAILED, DELETED
}
