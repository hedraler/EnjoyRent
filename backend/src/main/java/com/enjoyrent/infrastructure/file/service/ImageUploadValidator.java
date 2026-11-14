package com.enjoyrent.infrastructure.file.service;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.Semaphore;

/**
 * 上传图片的校验与规范化组件，负责识别真实JPEG或PNG格式，检查文件名、字节大小、尺寸和总像素。
 * 通过解码及重新编码移除原始元信息和尾部附加内容，计算最终内容哈希，并返回供FileService存储的ValidatedImage。
 * 限制单实例同时解码数量以控制内存开销，不负责数据库写入或磁盘持久化。
 */
@Component
@RequiredArgsConstructor
public class ImageUploadValidator {
    private final FileStorageProperties properties;
    private final Semaphore decoders = new Semaphore(2);

    /** 校验并规范化上传内容，单实例最多并行解码两张图片，避免无界放大内存使用。 */
    public ValidatedImage validate(MultipartFile file) {
        if (file == null || file.isEmpty()) throw bad("请选择非空图片");
        if (file.getSize() > properties.maxBytes()) throw tooLarge();
        String name = safeFilename(file.getOriginalFilename());
        if (!decoders.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "图片处理繁忙，请稍后重试");
        }
        try (InputStream stream = file.getInputStream()) {
            byte[] source = stream.readNBytes(properties.maxBytes() + 1);
            if (source.length > properties.maxBytes()) throw tooLarge();
            if (source.length == 0) throw bad("请选择非空图片");
            return decode(source, name);
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "图片损坏或无法读取");
        } finally {
            decoders.release();
        }
    }

    /** 在读取像素前检查图片尺寸，再以全新图像重编码，不信任上传声明的Content-Type。 */
    private ValidatedImage decode(byte[] source, String name) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(source))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw unsupported();
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!format.equals("jpeg") && !format.equals("png")) throw unsupported();
                String extension = format.equals("jpeg") ? "jpg" : "png";
                String uploadedExtension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                if (!(uploadedExtension.equals(extension) || (extension.equals("jpg") && uploadedExtension.equals("jpeg")))) {
                    throw bad("文件扩展名与真实图片格式不一致");
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > properties.maxWidth() || height > properties.maxHeight()
                        || (long) width * height > properties.maxPixels()) {
                    throw bad("图片尺寸或总像素超过限制");
                }
                BufferedImage decoded = reader.read(0);
                BufferedImage normalized = new BufferedImage(width, height,
                        extension.equals("png") ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                var graphics = normalized.createGraphics();
                try { graphics.drawImage(decoded, 0, 0, null); }
                finally { graphics.dispose(); decoded.flush(); }
                try (var output = new ByteArrayOutputStream()) {
                    if (!ImageIO.write(normalized, extension, output)) throw unsupported();
                    if (output.size() > properties.maxBytes()) throw tooLarge();
                    byte[] content = output.toByteArray();
                    return new ValidatedImage(content, name, "image/" + format, extension, sha256(content));
                } finally {
                    normalized.flush();
                }
            } finally {
                reader.dispose();
            }
        }
    }

    /** 去除客户端路径前缀，拒绝空名、控制字符及过长名称；原始名永不参与磁盘路径构造。 */
    private String safeFilename(String filename) {
        if (filename == null) throw bad("缺少文件名");
        String name = filename.substring(Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\')) + 1).trim();
        if (name.isBlank() || name.length() > 200 || name.indexOf(':') >= 0 || name.codePoints().anyMatch(Character::isISOControl)
                || name.lastIndexOf('.') <= 0) throw bad("文件名不合法");
        return name;
    }

    /** 计算实际存储内容的SHA-256，哈希不作为跨用户文件去重依据。 */
    private String sha256(byte[] content) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256不可用", exception); }
    }

    /** 创建不回显文件内容的输入校验异常。 */
    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    /** 创建统一的文件大小超限异常。 */
    private ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "图片大小超过限制");
    }

    /** 创建不支持文件格式的异常。 */
    private ResponseStatusException unsupported() {
        return new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "仅支持JPEG或PNG图片");
    }

    /**
     * 图片校验和规范化的内部结果，承载重新编码后的字节、安全展示文件名、媒体类型、扩展名及内容哈希。
     * 在ImageUploadValidator与FileService之间传递已处理内容，用于生成元数据和保存图片。
     */
    public record ValidatedImage(byte[] content, String originalFilename, String mediaType,
                                 String extension, String sha256) {
    }
}
