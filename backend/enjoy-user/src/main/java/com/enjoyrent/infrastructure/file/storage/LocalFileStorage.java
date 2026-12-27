package com.enjoyrent.infrastructure.file.storage;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import java.io.*;
import java.nio.file.*;

/**
 * FileStorage的本地磁盘实现，负责在配置的根目录下按存储键保存、加载和删除文件内容。
 * 维护公开和私有分类目录，校验路径边界，拒绝路径穿越、符号链接及覆盖已有对象，并提供可延迟读取的资源。
 */
@Component
public class LocalFileStorage implements FileStorage {
    private final Path root;

    /** 创建可信存储根及分类目录；相对目录以当前享租客项目根为基准。 */
    public LocalFileStorage(FileStorageProperties properties) throws IOException {
        Path configured = properties.storageRoot();
        Path working = Path.of("").toAbsolutePath().normalize();
        if (!configured.isAbsolute() && working.getFileName().toString().equals("backend")
                && Files.isRegularFile(working.resolve("../infra/compose.yml"))) {
            configured = working.getParent().resolve(configured);
        }
        Files.createDirectories(configured);
        root = configured.toRealPath();
        for (String directory : new String[]{"private", "public"}) {
            Files.createDirectories(root.resolve(directory));
            if (Files.isSymbolicLink(root.resolve(directory))
                    || !root.resolve(directory).toRealPath().getParent().equals(root)) {
                throw new IOException("文件分类目录必须位于存储根内且不能是符号链接");
            }
        }
    }

    /** 以CREATE_NEW写入已校验内容，文件完成前由数据库PENDING状态阻止读取。 */
    @Override
    public void put(String key, byte[] content) throws IOException {
        Path target = resolve(key);
        boolean created = false;
        try {
            OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            created = true;
            try (output) { output.write(content); }
        } catch (IOException exception) {
            if (created) {
                try { Files.deleteIfExists(target); }
                catch (IOException cleanup) { exception.addSuppressed(cleanup); }
            }
            throw exception;
        }
    }

    /** 验证普通文件后返回延迟读取资源，避免HEAD请求预先打开输入流。 */
    @Override
    public Resource load(String key) throws IOException {
        Path file = resolve(key);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new FileNotFoundException("文件不存在");
        return new StoredResource(file);
    }

    /** 仅删除通过存储键校验的文件，不递归删除目录。 */
    @Override
    public void delete(String key) throws IOException {
        Files.deleteIfExists(resolve(key));
    }

    /** 只接受分类目录加UUID和受支持扩展名，并复核实际父目录位于根内。 */
    private Path resolve(String key) throws IOException {
        if (key == null || !key.matches("(private|public)/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.(jpg|png)")) {
            throw new IOException("存储键格式不合法");
        }
        Path file = root.resolve(key).normalize();
        Path parent = file.getParent();
        if (!file.startsWith(root) || Files.isSymbolicLink(parent) || !parent.toRealPath().getParent().equals(root)
                || Files.isSymbolicLink(file)) {
            throw new IOException("文件路径不安全");
        }
        return file;
    }

    /**
     * 本地存储文件的Resource适配器，负责查询内容长度，并在响应真正读取内容时打开文件流。
     * 支持HEAD请求只查询信息而不预先打开流，打开文件时禁止跟随最终符号链接，资源描述不包含物理路径。
     */
    private static final class StoredResource extends AbstractResource {
        private final Path path;

        /** 保存已经校验过的普通文件路径，不在构造时打开输入流。 */
        private StoredResource(Path path) { this.path = path; }

        /** 提供不包含物理路径的资源描述。 */
        @Override public String getDescription() { return "enjoy-rent stored image"; }

        /** 在HTTP输出真正读取内容时打开输入流，由资源转换器负责关闭。 */
        @Override public InputStream getInputStream() throws IOException {
            return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
        }

        /** 查询实际文件字节数，用于与元数据核对。 */
        @Override public long contentLength() throws IOException { return Files.size(path); }
    }
}
