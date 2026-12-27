package com.enjoyrent.infrastructure.file.service;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import com.enjoyrent.infrastructure.file.model.FileObject;
import com.enjoyrent.infrastructure.file.service.FileService.Download;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 为列表和推荐卡生成有限尺寸的公开图片，保留原比例和 PNG 透明度。
 * 文件服务逐次检查状态、权限及原文件长度后才调用。只缓存压缩结果，不存储访问许可。
 */
@Component
@RequiredArgsConstructor
public class PublicThumbnails {
    private static final Set<Integer> WIDTHS = Set.of(160, 384, 512, 768, 1024);
    private final FileStorageProperties limits;
    // 一个列表首屏最多 12 个互异文件。缓存命中不占名额，排队时不打开原文件流。
    private final Semaphore admitted = new Semaphore(12);
    private final Semaphore decoders = new Semaphore(2, true);
    private final Cache<Key, byte[]> cache = Caffeine.newBuilder()
            .maximumWeight(8 * 1024 * 1024)
            .weigher((Key key, byte[] bytes) -> 256 + bytes.length)
            .expireAfterAccess(Duration.ofMinutes(20))
            .build();

    /** 将文件标识、实际存储对象、内容摘要及尺寸绑定，禁止不同版本共用缩略图。 */
    private record Key(long id, String storageKey, String digest, int width) { }

    /** 相同图片同一尺寸的并发请求合并生成，超出处理能力或无体积收益时返回已授权原件。 */
    Download resize(FileObject file, Download original, int width) {
        if (!WIDTHS.contains(width)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持该缩略图宽度");
        }
        if (!original.publiclyReadable() || original.size() > limits.maxBytes()) {
            return original;
        }
        var key = new Key(file.getId(), file.getStorageKey(), file.getSha256(), width);
        byte[] content = cache.get(key, ignored -> generate(original, width));
        if (content == null || content.length == 0) {
            return original;
        }
        return new Download(new ByteArrayResource(content), original.mediaType(),
                original.filename(), content.length, true);
    }

    /** 同一批冷缓存请求按顺序取得解码名额。超出一屏容量时立即回退，避免占满请求线程。 */
    private byte[] generate(Download original, int width) {
        if (!admitted.tryAcquire()) {
            return null;
        }
        try {
            if (!decoders.tryAcquire(2, TimeUnit.SECONDS)) {
                return null;
            }
            try {
                return readThumbnail(original, width);
            } finally {
                decoders.release();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } finally {
            admitted.release();
        }
    }

    /** 先校验格式和像素上限，再按目标尺寸抽样。解码失败不缓存，允许下一次读取重试。 */
    private byte[] readThumbnail(Download original, int width) {
        try (var stream = original.resource().getInputStream();
             var input = new MemoryCacheImageInputStream(stream)) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            var reader = readers.next();
            try {
                boolean png = "image/png".equals(original.mediaType());
                if (!(png || "image/jpeg".equals(original.mediaType()))
                        || !reader.getFormatName().equalsIgnoreCase(png ? "png" : "jpeg")) {
                    return null;
                }
                reader.setInput(input, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > limits.maxWidth() || h > limits.maxHeight()
                        || (long) w * h > limits.maxPixels()) {
                    return null;
                }
                double scale = Math.min((double) width / w, Math.min(1024, width * 2.0) / h);
                if (scale >= 1) {
                    return new byte[0];
                }
                var param = reader.getDefaultReadParam();
                int sample = Math.max(1, (int) (0.5 / scale));
                param.setSourceSubsampling(sample, sample, 0, 0);
                var decoded = reader.read(0, param);
                try {
                    int targetWidth = Math.max(1, (int) Math.round(w * scale));
                    int targetHeight = Math.max(1, (int) Math.round(h * scale));
                    byte[] bytes = encode(decoded, targetWidth, targetHeight, png);
                    return bytes.length < original.size() ? bytes : new byte[0];
                } finally {
                    decoded.flush();
                }
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException failed) {
            return null;
        }
    }

    /** 使用高质量插值重新采样，仅写入像素，不传递原文件的额外元数据或创建磁盘临时文件。 */
    private byte[] encode(BufferedImage source, int width, int height, boolean png) throws IOException {
        var small = new BufferedImage(width, height, png ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var graphics = small.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        var writer = ImageIO.getImageWritersByFormatName(png ? "png" : "jpeg").next();
        try (var bytes = new ByteArrayOutputStream();
             var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            var param = writer.getDefaultWriteParam();
            if (!png) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(0.82f);
            }
            writer.write(null, new IIOImage(small, null, null), param);
            output.flush();
            return bytes.toByteArray();
        } finally {
            writer.dispose();
            small.flush();
        }
    }
}
