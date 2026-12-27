package com.enjoyrent.infrastructure.file;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import com.enjoyrent.infrastructure.file.controller.FileController;
import com.enjoyrent.infrastructure.file.model.FileActor;
import com.enjoyrent.infrastructure.file.model.FileObject;
import com.enjoyrent.infrastructure.file.service.FileMetadataService;
import com.enjoyrent.infrastructure.file.service.FileService;
import com.enjoyrent.infrastructure.file.service.ImageUploadValidator;
import com.enjoyrent.infrastructure.file.service.PublicThumbnails;
import com.enjoyrent.infrastructure.file.storage.FileStorage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 验证公开照片的缩放、实际传输量、缓存隔离与权限边界。原图采用项目内公开样例和测试生成的图片。 */
class PublicThumbnailsTest {
    private final FileStorageProperties limits = new FileStorageProperties(
            Path.of("unused"), 5242880, 6000, 6000, 12000000);
    private final FileMetadataService metadata = mock(FileMetadataService.class);
    private final FileStorage storage = mock(FileStorage.class);
    private final ImageUploadValidator validator = new ImageUploadValidator(limits);
    private final FileService files = new FileService(validator, metadata, storage, new PublicThumbnails(limits));

    /** 按实际上传流程重新编码，持久层仅提供测试内存数据。 */
    private FileObject prepare(long id, byte[] bytes, String name) throws IOException {
        var safe = validator.validate(new MockMultipartFile("file", name, null, bytes));
        var file = new FileObject();
        file.setId(id);
        file.setStatus("READY");
        file.setUploaderUserId(28L);
        file.setPurpose("PUBLIC_IMAGE");
        file.setVisibility("PUBLIC");
        file.setStorageKey("public/" + id);
        file.setMediaType(safe.mediaType());
        file.setOriginalFilename(name);
        file.setSha256(safe.sha256());
        file.setSizeBytes((long) safe.content().length);
        when(metadata.find(id)).thenReturn(file);
        when(storage.load(file.getStorageKey())).thenReturn(new ByteArrayResource(safe.content()));
        return file;
    }

    /** 使用七个不同的公开房源封面，比较规范化原件与手机端 384 像素档位的实际字节数和宽高比。 */
    @Test
    void sevenDemoCoversFitMobileBudget() throws Exception {
        var dir = Path.of("../../infra/scripts/database/images");
        long originals = 0, previews = 0, id = 0;
        var controller = new FileController(files);
        for (String name : List.of("living", "dining", "studio", "south-bed", "suzhou-bed", "family", "desk-bed")) {
            var photo = Files.readAllBytes(dir.resolve(name + ".jpg"));
            prepare(++id, photo, name + ".jpg");
            var original = files.content(id, null, null);
            var response = controller.content(id, 384, null);
            var body = response.getBody().getContentAsByteArray();
            var preview = ImageIO.read(new ByteArrayInputStream(body));
            var source = ImageIO.read(new ByteArrayInputStream(photo));
            assertThat(preview.getWidth()).isEqualTo(384);
            assertThat(preview.getHeight()).isEqualTo((int) Math.round(384.0 * source.getHeight() / source.getWidth()));
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
            assertThat(response.getHeaders().getContentLength()).isEqualTo(body.length);
            assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeaders().getContentDisposition().isInline()).isTrue();
            assertThat(body.length).isLessThan((int) original.size());
            originals += original.size();
            previews += body.length;
            source.flush();
            preview.flush();
        }
        System.out.printf("Seven public JPEG covers: original=%d thumbnail384=%d%n", originals, previews);
        assertThat(previews).isLessThan(500_000L);
        assertThat(previews).isLessThan(originals / 2);
    }

    /** 已缓存的公开内容被撤回后不可继续读取，上传者也不能将证件当作公开缩略图。 */
    @Test
    void cacheNeverBypassesFileChecks() throws Exception {
        var row = prepare(1L, FileTestImages.image("jpeg", 800, 600), "test.jpg");
        var small = files.content(1L, null, 160);
        assertThat(small.size()).isLessThan(row.getSizeBytes());
        row.setStatus("DELETED");
        assertThatThrownBy(() -> files.content(1L, null, 160))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        row.setStatus("READY");
        row.setPurpose("OWNER_IDENTITY");
        row.setVisibility("PRIVATE");
        var owner = new FileActor(28L, false);
        assertThatThrownBy(() -> files.content(1L, null, 160))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThatThrownBy(() -> files.content(1L, owner, 160))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
        assertThat(files.content(1L, owner, null).publiclyReadable()).isFalse();
        verify(storage, times(2)).load(row.getStorageKey());
    }

    /** 重叠请求只解码一次，文件标识相同但版本改变时不能复用旧内容。 */
    @Test
    void concurrentReadsShareEncodingOnlyForTheSameVersion() throws Exception {
        var row = prepare(1L, FileTestImages.image("jpeg", 800, 600), "test.jpg");
        var resource = mock(Resource.class);
        byte[] original = storage.load(row.getStorageKey()).getContentAsByteArray();
        when(resource.contentLength()).thenReturn(row.getSizeBytes());
        when(resource.getInputStream()).thenAnswer(call -> new ByteArrayInputStream(original));
        when(storage.load(row.getStorageKey())).thenReturn(resource);
        try (var threads = Executors.newFixedThreadPool(6)) {
            Callable<Long> task = () -> files.content(1L, null, 384).size();
            for (var result : threads.invokeAll(IntStream.range(0, 15).mapToObj(i -> task).toList())) {
                assertThat(result.get()).isLessThan(row.getSizeBytes());
            }
        }
        verify(resource, times(1)).getInputStream();
        row.setSha256("replacement");
        files.content(1L, null, 384);
        verify(resource, times(2)).getInputStream();
        when(resource.contentLength()).thenReturn(1L);
        assertThatThrownBy(() -> files.content(1L, null, 384))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("503");
    }

    /** 两条解码线程同时处于冷启动时，同批第三张封面可以排队，不应在原先的 750 毫秒提前回退。 */
    @Test
    void coldBurstWaitsForAFreeDecoderWithoutOpeningMoreStreams() throws Exception {
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var thirdRead = new CountDownLatch(1);
        var file = prepare(3L, FileTestImages.image("jpeg", 800, 600), "third.jpg");
        var original = storage.load(file.getStorageKey()).getContentAsByteArray();
        var resource = mock(Resource.class);
        when(resource.contentLength()).thenReturn(file.getSizeBytes());
        when(resource.getInputStream()).thenAnswer(call -> {
            started.countDown();
            if (!release.await(8, TimeUnit.SECONDS)) {
                throw new IOException("等待测试放行超时");
            }
            return new ByteArrayInputStream(original);
        });
        for (long id : List.of(1L, 2L)) {
            var row = prepare(id, original, "first.jpg");
            row.setSizeBytes((long) original.length);
            when(storage.load(row.getStorageKey())).thenReturn(resource);
        }
        var third = mock(Resource.class);
        when(third.contentLength()).thenAnswer(call -> {
            thirdRead.countDown();
            return file.getSizeBytes();
        });
        when(third.getInputStream()).thenAnswer(call -> new ByteArrayInputStream(original));
        when(storage.load(file.getStorageKey())).thenReturn(third);
        try (var workers = Executors.newFixedThreadPool(3)) {
            var first = workers.submit(() -> files.content(1L, null, 384));
            var second = workers.submit(() -> files.content(2L, null, 384));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                var queued = workers.submit(() -> files.content(3L, null, 384));
                assertThat(thirdRead.await(3, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> queued.get(950, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
                verify(third, never()).getInputStream();
                release.countDown();
                assertThat(queued.get(5, TimeUnit.SECONDS).size()).isLessThan(file.getSizeBytes());
            } finally {
                release.countDown();
            }
            assertThat(first.get(5, TimeUnit.SECONDS).size()).isLessThan(file.getSizeBytes());
            assertThat(second.get(5, TimeUnit.SECONDS).size()).isLessThan(file.getSizeBytes());
        }
    }

    /** 禁止任意尺寸和放大小图，透明 PNG 缩放后仍保留透明通道。 */
    @Test
    void widthAllowlistNoUpscalingAndAlpha() throws Exception {
        prepare(2L, FileTestImages.image("jpeg", 24, 12), "tiny.jpg");
        assertThatThrownBy(() -> files.content(2L, null, 99999))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        for (int width : List.of(160, 384, 512, 768, 1024)) {
            assertThat(files.content(2L, null, width).size()).isEqualTo(files.content(2L, null, null).size());
        }
        var png = new BufferedImage(640, 320, BufferedImage.TYPE_INT_ARGB);
        png.setRGB(0, 0, 0xff123456);
        var output = new ByteArrayOutputStream();
        ImageIO.write(png, "png", output);
        prepare(3L, output.toByteArray(), "photo.png");
        var result = files.content(3L, null, 160);
        assertThat(result.mediaType()).isEqualTo("image/png");
        try (var stream = result.resource().getInputStream()) {
            var small = ImageIO.read(stream);
            assertThat(small.getWidth()).isEqualTo(160);
            assertThat(small.getHeight()).isEqualTo(80);
            assertThat(small.getRGB(30, 30) >>> 24).isZero();
        }
    }
}
