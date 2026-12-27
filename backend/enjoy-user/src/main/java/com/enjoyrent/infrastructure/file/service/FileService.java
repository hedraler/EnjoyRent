package com.enjoyrent.infrastructure.file.service;

import com.enjoyrent.infrastructure.file.dto.FileResponse;
import com.enjoyrent.infrastructure.file.model.*;
import com.enjoyrent.infrastructure.file.storage.FileStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.UUID;

/**
 * 文件业务服务，负责协调图片校验、文件元数据状态和二进制内容存储，完成上传、信息查询及内容读取。
 * 统一检查操作身份、文件归属和公开或私有访问权限，并在上传失败时尝试状态补偿和内容清理。
 * 数据库状态无法确认时保留磁盘内容供后续核查，不将数据库和磁盘操作视为原子事务。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FileService {
    private final ImageUploadValidator validator;
    private final FileMetadataService metadata;
    private final FileStorage storage;
    private final PublicThumbnails thumbnails;

    /** 根据真实登录身份创建文件；用途决定访问分类，不接受客户端的上传者或公开标志。 */
    public FileResponse upload(MultipartFile input, FilePurpose purpose, FileActor actor) {
        if (actor == null || !actor.authenticated()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        if (purpose == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择文件用途");
        var image = validator.validate(input);
        FileObject file = new FileObject();
        file.setUploaderUserId(actor.userId());
        file.setOriginalFilename(image.originalFilename());
        file.setMediaType(image.mediaType());
        file.setSizeBytes((long) image.content().length);
        file.setVisibility(purpose.visibility().name());
        file.setPurpose(purpose.name());
        file.setStatus(FileStatus.PENDING.name());
        file.setStorageKey(purpose.visibility().name().toLowerCase(java.util.Locale.ROOT)
                + "/" + UUID.randomUUID() + "." + image.extension());
        metadata.createPending(file);
        boolean stored = false;
        try {
            storage.put(file.getStorageKey(), image.content());
            stored = true;
            metadata.ready(file.getId(), image.sha256());
            file.setSha256(image.sha256());
            file.setStatus(FileStatus.READY.name());
            return FileResponse.from(file);
        } catch (IOException | RuntimeException exception) {
            compensate(file, stored);
            log.warn("文件{}上传失败", file.getId(), exception);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件上传失败，请稍后重试");
        }
    }

    /** 元数据仅供上传者或管理员查询，包括标为公开的文件，以免暴露其他用户的上传记录。 */
    public FileResponse info(Long id, FileActor actor) {
        FileObject file = readyFile(id);
        if (!ownerOrAdmin(file, actor)) throw notFound();
        return FileResponse.from(file);
    }

    /** 公开图片可匿名读取，私有图片只允许上传者或管理员；未授权时统一返回404。 */
    public Download content(Long id, FileActor actor, Integer width) {
        FileObject file = readyFile(id);
        boolean visible = FileVisibility.PUBLIC.name().equals(file.getVisibility());
        if (!visible && !ownerOrAdmin(file, actor)) throw notFound();
        if (width != null && (!visible || !FilePurpose.PUBLIC_IMAGE.name().equals(file.getPurpose()))) {
            throw notFound();
        }
        try {
            Resource resource = storage.load(file.getStorageKey());
            if (resource.contentLength() != file.getSizeBytes()) {
                throw new IOException("存储内容大小与元数据不一致");
            }
            var original = new Download(resource, file.getMediaType(), file.getOriginalFilename(),
                    file.getSizeBytes(), visible);
            return width == null ? original : thumbnails.resize(file, original, width);
        } catch (FileNotFoundException exception) {
            throw notFound();
        } catch (IOException exception) {
            log.warn("文件{}读取失败", id, exception);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "文件服务暂不可用");
        }
    }

    /** 只返回有效ID下的READY文件，失败、处理中、已删除及不存在的对象统一不可读。 */
    private FileObject readyFile(Long id) {
        if (id == null || id <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文件ID不合法");
        FileObject file = metadata.find(id);
        if (file == null || !FileStatus.READY.name().equals(file.getStatus())) throw notFound();
        return file;
    }

    /** 校验后端认证身份与文件归属，管理员权限必须来自当前安全上下文。 */
    private boolean ownerOrAdmin(FileObject file, FileActor actor) {
        return actor != null && actor.authenticated()
                && (actor.administrator() || actor.userId().equals(file.getUploaderUserId()));
    }

    /** 先确认元数据已变为FAILED再删除本次写入的文件，数据库提交结果不确定时保留内容供恢复。 */
    private void compensate(FileObject file, boolean stored) {
        try {
            if (metadata.failed(file.getId()) && stored) storage.delete(file.getStorageKey());
        } catch (RuntimeException | IOException cleanup) {
            log.warn("文件{}清理未完成，需要后续核查", file.getId(), cleanup);
        }
    }

    /** 使用同一提示隐藏文件不存在、未就绪或无权访问的具体原因。 */
    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "文件不存在或不可访问");
    }

    /**
     * 文件内容读取的内部结果，承载已完成授权的资源、媒体类型、展示文件名、大小及公开标记。
     * 供FileController设置响应头并输出内容，不作为JSON直接返回，也不向客户端暴露物理路径。
     */
    public record Download(Resource resource, String mediaType, String filename, long size, boolean publiclyReadable) { }
}
