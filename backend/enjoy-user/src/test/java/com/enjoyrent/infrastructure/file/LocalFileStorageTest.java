package com.enjoyrent.infrastructure.file;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import com.enjoyrent.infrastructure.file.storage.LocalFileStorage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

/**
 * 本地文件存储的单元测试，负责验证内容写入、延迟读取、幂等删除、防覆盖及路径安全边界。
 * 使用独立临时目录，不访问开发上传目录；系统允许创建符号链接时，同时验证链接目标被拒绝。
 */
class LocalFileStorageTest {
    @TempDir Path temporary;
    private LocalFileStorage storage;
    private Path root;
    private String key;

    /** 在临时目录创建独立存储，避免读写用户已有文件。 */
    @BeforeEach
    void setup() throws Exception {
        root = temporary.resolve("storage");
        storage = new LocalFileStorage(new FileStorageProperties(root, 1024, 20, 20, 400));
        key = "private/" + UUID.randomUUID() + ".png";
    }

    /** 验证普通对象可写入和延迟打开，删除允许重复执行。 */
    @Test
    void roundTripAndIdempotentDelete() throws Exception {
        storage.put(key, new byte[]{1, 2, 3});
        var resource = storage.load(key);
        assertThat(resource.contentLength()).isEqualTo(3);
        assertThat(resource.getDescription()).doesNotContain(root.toString());
        try (var input = resource.getInputStream()) { assertThat(input.readAllBytes()).containsExactly(1, 2, 3); }
        storage.delete(key);
        storage.delete(key);
        assertThatThrownBy(() -> storage.load(key)).isInstanceOf(IOException.class);
    }

    /** 验证重复存储键拒绝覆盖，失败清理不会删除原来已有的对象。 */
    @Test
    void refusesOverwriteWithoutDeletingOriginal() throws Exception {
        storage.put(key, new byte[]{1});
        assertThatThrownBy(() -> storage.put(key, new byte[]{2})).isInstanceOf(FileAlreadyExistsException.class);
        try (var input = storage.load(key).getInputStream()) { assertThat(input.readAllBytes()).containsExactly(1); }
    }

    /** 验证相对穿越、绝对路径、不支持扩展名及非UUID存储键全部被拒绝。 */
    @Test
    void rejectsTraversalAndUntrustedKeys() {
        for (String invalid : new String[]{"../outside.png", "private/../../outside.png", "C:/outside.png",
                "/etc/passwd", "private/test.png", "public/" + UUID.randomUUID() + ".html"}) {
            assertThatThrownBy(() -> storage.put(invalid, new byte[]{1})).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> storage.load(invalid)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> storage.delete(invalid)).isInstanceOf(IOException.class);
        }
    }

    /** 在系统允许创建符号链接时，验证内容读取与删除拒绝链接到存储根之外的文件。 */
    @Test
    void rejectsSymbolicLinkTargets() throws Exception {
        Path outside = temporary.resolve("outside.png");
        Files.write(outside, new byte[]{7});
        try { Files.createSymbolicLink(root.resolve(key), outside); }
        catch (IOException | UnsupportedOperationException exception) {
            Assumptions.assumeTrue(false, "当前系统不允许测试进程创建符号链接");
        }
        assertThatThrownBy(() -> storage.load(key)).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> storage.delete(key)).isInstanceOf(IOException.class);
        assertThat(Files.readAllBytes(outside)).containsExactly(7);
    }
}
