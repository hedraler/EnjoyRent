package com.enjoyrent.infrastructure.file;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import com.enjoyrent.infrastructure.file.controller.FileController;
import com.enjoyrent.infrastructure.file.model.FileObject;
import com.enjoyrent.infrastructure.file.service.FileMetadataService;
import com.enjoyrent.infrastructure.file.service.FileService;
import com.enjoyrent.infrastructure.file.service.ImageUploadValidator;
import com.enjoyrent.infrastructure.file.service.PublicThumbnails;
import com.enjoyrent.infrastructure.file.storage.LocalFileStorage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 通过回环 HTTP 读取公开封面，核对实际响应、原件回退及撤回权限后的行为。
 * 使用项目 FileController、文件服务和临时磁盘，只有元数据查询使用替身。测试不读取用户上传目录。
 */
@EnabledIfEnvironmentVariable(named = "ER_UX_COVERS", matches = "demo|[1-9]|1[0-2]")
class PublicCoverHttpIT {
    /** 只注册文件控制器所需的 MVC 组件，不启动业务数据库和后台任务。 */
    @EnableWebMvc
    static class WebConfiguration { }

    /** 保存本次读取到的公开图片及其元数据，供逐项核对。 */
    record Cover(FileObject file, byte[] original) { }

    /** 读取本次采样的已公开内容。演示模式额外走一次真实上传校验和重编码。 */
    List<Cover> prepare(FileMetadataService metadata, LocalFileStorage storage,
                                ImageUploadValidator validator) throws Exception {
        String selection = System.getenv("ER_UX_COVERS");
        var names = List.of("living", "dining", "studio", "south-bed", "suzhou-bed", "family", "desk-bed");
        boolean demo = "demo".equals(selection);
        int count = demo ? names.size() : Integer.parseInt(selection);
        var covers = new ArrayList<Cover>();
        for (int i = 1; i <= count; i++) {
            byte[] bytes;
            if (demo) {
                String name = names.get(i - 1) + ".jpg";
                var path = Path.of("../../infra/scripts/database/images").resolve(name);
                var upload = new MockMultipartFile("file", name, null, Files.readAllBytes(path));
                bytes = validator.validate(upload).content();
            } else {
                var path = Path.of("target", "ux-covers", i + ".image").toAbsolutePath().normalize();
                assertEquals(path, path.toRealPath());
                assertTrue(Files.isRegularFile(path) && Files.size(path) <= 5 * 1024 * 1024);
                bytes = Files.readAllBytes(path);
            }
            assertTrue(bytes.length > 8);
            boolean png = bytes[0] == (byte) 0x89 && bytes[1] == 'P';
            assertTrue(png || bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8);
            var row = new FileObject();
            row.setId((long) i);
            row.setStatus("READY");
            row.setPurpose("PUBLIC_IMAGE");
            row.setVisibility("PUBLIC");
            row.setMediaType(png ? "image/png" : "image/jpeg");
            row.setOriginalFilename(png ? "cover.png" : "cover.jpg");
            row.setStorageKey("public/" + UUID.randomUUID() + (png ? ".png" : ".jpg"));
            row.setSha256(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
            row.setSizeBytes((long) bytes.length);
            storage.put(row.getStorageKey(), bytes);
            when(metadata.find(row.getId())).thenReturn(row);
            covers.add(new Cover(row, bytes));
        }
        return covers;
    }

    /** 为候选控制器创建只监听回环地址、由操作系统分配端口的 Tomcat。 */
    Tomcat server(Path root, GenericWebApplicationContext app) throws IOException {
        var tomcat = new Tomcat();
        tomcat.setBaseDir(Files.createDirectory(root.resolve("tomcat")).toString());
        tomcat.setPort(0);
        assertTrue(tomcat.getConnector().setProperty("address", "127.0.0.1"));
        var web = tomcat.addContext("", Files.createDirectory(root.resolve("empty")).toString());
        Tomcat.addServlet(web, "files", new DispatcherServlet(app)).setLoadOnStartup(1);
        web.addServletMappingDecoded("/", "files");
        return tomcat;
    }

    /** 请求测试实例中的文件地址，不跟随任何重定向。 */
    private HttpRequest request(int port, long id, String query) {
        var url = URI.create("http://127.0.0.1:" + port + "/api/files/" + id + "/content" + query);
        return HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(12)).GET().build();
    }

    /** 核对所有成功响应的媒体类型、安全响应头和实际体长。 */
    private byte[] content(HttpResponse<byte[]> result, FileObject row) {
        assertEquals(200, result.statusCode());
        assertEquals(row.getMediaType(), result.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("nosniff", result.headers().firstValue("X-Content-Type-Options").orElseThrow());
        assertEquals(result.body().length, result.headers().firstValueAsLong("Content-Length").orElseThrow());
        return result.body();
    }

    /** 确认缩图按原比例生成。无收益、过小或过载时只允许回退到相同原件。 */
    private boolean resized(Cover source, byte[] small) throws IOException {
        if (Arrays.equals(source.original(), small)) {
            return false;
        }
        assertTrue(small.length < source.original().length);
        var photo = ImageIO.read(new ByteArrayInputStream(source.original()));
        var preview = ImageIO.read(new ByteArrayInputStream(small));
        try {
            double scale = Math.min(384.0 / photo.getWidth(), 768.0 / photo.getHeight());
            assertEquals(Math.max(1, Math.round(photo.getWidth() * scale)), preview.getWidth());
            assertEquals(Math.max(1, Math.round(photo.getHeight() * scale)), preview.getHeight());
        } finally {
            photo.flush();
            preview.flush();
        }
        return true;
    }

    /** 同时取回首批响应，再验证无宽度原图、不支持的宽度以及撤回权限后的缓存隔离。 */
    @Test
    void actualResponsesMatchTheSample(@TempDir Path work) throws Exception {
        var limits = new FileStorageProperties(work.resolve("storage"), 5242880, 6000, 6000, 12000000);
        var storage = new LocalFileStorage(limits);
        var validator = new ImageUploadValidator(limits);
        var metadata = mock(FileMetadataService.class);
        var covers = prepare(metadata, storage, validator);
        var files = new FileService(validator, metadata, storage, new PublicThumbnails(limits));
        try (var app = new GenericWebApplicationContext();
             var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                     .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build()) {
            new AnnotatedBeanDefinitionReader(app).register(WebConfiguration.class);
            app.registerBean(FileController.class, () -> new FileController(files));
            var tomcat = server(work, app);
            try {
                tomcat.start();
                int port = tomcat.getConnector().getLocalPort();
                assertTrue(port > 0);
                var body = HttpResponse.BodyHandlers.ofByteArray();
                long start = System.nanoTime();
                var batch = covers.stream().map(c -> client.sendAsync(
                        request(port, c.file().getId(), "?width=384"), body)).toList();
                java.util.concurrent.CompletableFuture.allOf(
                        batch.toArray(java.util.concurrent.CompletableFuture[]::new)).get(30, java.util.concurrent.TimeUnit.SECONDS);
                long batchMicros = (System.nanoTime() - start) / 1000;
                long originals = 0, previews = 0, retriedBytes = 0;
                int late = 0;
                int scaled = 0;
                for (int index = 0; index < covers.size(); index++) {
                    var cover = covers.get(index);
                    var small = content(batch.get(index).get(), cover.file());
                    var retry = content(client.send(request(port, cover.file().getId(), "?width=384"), body),
                            cover.file());
                    if (resized(cover, small)) {
                        scaled++;
                        assertArrayEquals(small, retry);
                    } else if (resized(cover, retry)) {
                        late++;
                    }
                    retriedBytes += retry.length;
                    var raw = client.send(request(port, cover.file().getId(), ""), body);
                    assertArrayEquals(cover.original(), content(raw, cover.file()));
                    originals += raw.body().length;
                    previews += small.length;
                }
                assertEquals(400, client.send(request(port, 1, "?width=385"), body).statusCode());
                covers.getFirst().file().setVisibility("PRIVATE");
                assertEquals(404, client.send(request(port, 1, "?width=384"), body).statusCode());
                assertEquals(404, client.send(request(port, 1, ""), body).statusCode());
                if ("demo".equals(System.getenv("ER_UX_COVERS"))) {
                    assertEquals(7, scaled);
                    assertTrue(previews < 500_000);
                }
                System.out.printf("UX_HTTP_COVERS %d %d %d %d%n", covers.size(), originals, previews, scaled);
                System.out.printf("UX_COVER_RETRY %d %d %d%n", late, retriedBytes, batchMicros);
            } finally {
                try {
                    tomcat.stop();
                } finally {
                    tomcat.destroy();
                }
            }
        }
    }
}
