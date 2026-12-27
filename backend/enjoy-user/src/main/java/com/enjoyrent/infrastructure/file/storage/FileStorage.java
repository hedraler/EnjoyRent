package com.enjoyrent.infrastructure.file.storage;

import org.springframework.core.io.Resource;
import java.io.IOException;

/**
 * 文件二进制内容的存储接口，约定按存储键新建、加载和删除对象的能力。
 * 供FileService调用以隔离具体存储实现，当前由LocalFileStorage实现；调用方使用服务端生成的存储键，不直接指定物理路径。
 */
public interface FileStorage {
    /** 新建存储对象；拒绝覆盖已有对象，写入失败时清理本次创建的不完整文件。 */
    void put(String key, byte[] content) throws IOException;

    /** 返回可延迟打开的文件资源；对象不存在或不是普通文件时抛出IOException。 */
    Resource load(String key) throws IOException;

    /** 删除指定存储对象，目标不存在时允许重复执行。 */
    void delete(String key) throws IOException;
}
