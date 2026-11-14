package com.enjoyrent.infrastructure.file;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import com.enjoyrent.infrastructure.file.service.ImageUploadValidator;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import static org.assertj.core.api.Assertions.*;

/**
 * 图片上传校验器的单元测试，负责验证真实格式识别、扩展名匹配、输入大小、尺寸像素边界和文件名处理。
 * 使用真实图像解码与编码检查规范化结果及尾部附加内容清除，不启动服务。
 */
class ImageUploadValidatorTest {
    /** 创建适合小图片测试的校验器。 */
    private ImageUploadValidator validator(int maxBytes, int width, int height, long pixels) {
        return new ImageUploadValidator(new FileStorageProperties(Path.of("unused"), maxBytes, width, height, pixels));
    }

    /** 验证有效PNG可处理，尾部附加文本不进入规范化结果，哈希基于实际存储字节。 */
    @Test
    void normalizesPngAndRemovesTrailingPayload() throws Exception {
        var input = new ByteArrayOutputStream();
        input.write(FileTestImages.image("png", 4, 4));
        input.write("<script>test-payload</script>".getBytes(StandardCharsets.UTF_8));
        var result = validator(1024, 20, 20, 400).validate(
                new MockMultipartFile("file", "test.png", "text/html", input.toByteArray()));
        assertThat(result.mediaType()).isEqualTo("image/png");
        assertThat(new String(result.content(), StandardCharsets.ISO_8859_1)).doesNotContain("test-payload");
        assertThat(result.sha256()).isEqualTo(HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(result.content())));
    }

    /** 验证媒体类型由真实JPEG决定，不信任客户端声明的MIME。 */
    @Test
    void detectsJpegFromActualBytes() throws Exception {
        var result = validator(2048, 20, 20, 400).validate(new MockMultipartFile(
                "file", "test.jpeg", "application/octet-stream", FileTestImages.image("jpeg", 4, 4)));
        assertThat(result.mediaType()).isEqualTo("image/jpeg");
        assertThat(result.extension()).isEqualTo("jpg");
    }

    /** 验证文件名扩展名与真实格式不一致时拒绝处理。 */
    @Test
    void rejectsMismatchedExtension() throws Exception {
        assertStatus(400, () -> validator(2048, 20, 20, 400).validate(new MockMultipartFile(
                "file", "fake.jpg", "image/jpeg", FileTestImages.image("png", 4, 4))));
    }

    /** 验证声明为图片的文本以及被截断的PNG均无法通过解码校验。 */
    @Test
    void rejectsFakeAndTruncatedImages() {
        var validator = validator(2048, 20, 20, 400);
        assertStatus(415, () -> validator.validate(new MockMultipartFile("file", "a.png", "image/png", "hello".getBytes())));
        assertStatus(415, () -> validator.validate(new MockMultipartFile("file", "a.png", "image/png",
                new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10})));
    }

    /** 验证空输入和声明超过上限的文件分别返回400和413。 */
    @Test
    void rejectsEmptyAndOversizedInput() {
        var validator = validator(32, 20, 20, 400);
        assertStatus(400, () -> validator.validate(new MockMultipartFile("file", "empty.png", "image/png", new byte[0])));
        assertStatus(413, () -> validator.validate(new MockMultipartFile("file", "large.png", "image/png", new byte[33])));
    }

    /** 验证即使文件大小元数据伪报，实际输入流仍只能读到上限加一个字节。 */
    @Test
    void boundsActualStreamWhenDeclaredSizeLies() {
        var file = new MockMultipartFile("file", "large.png", "image/png", new byte[33]) {
            /** 模拟不可信的大小元数据，实际输入仍有33字节。 */
            @Override public long getSize() { return 1; }
        };
        assertStatus(413, () -> validator(32, 20, 20, 400).validate(file));
    }

    /** 验证图像尺寸与像素上限在完整像素解码前生效。 */
    @Test
    void boundsDimensionsAndPixels() throws Exception {
        byte[] image = FileTestImages.image("png", 10, 10);
        assertStatus(400, () -> validator(2048, 9, 20, 400).validate(new MockMultipartFile("file", "a.png", "image/png", image)));
        assertStatus(400, () -> validator(2048, 20, 20, 99).validate(new MockMultipartFile("file", "a.png", "image/png", image)));
    }

    /** 验证路径只保留展示文件名，控制字符和NTFS流分隔符不会进入元数据。 */
    @Test
    void sanitizesDisplayFilename() throws Exception {
        byte[] image = FileTestImages.image("png", 2, 2);
        var validator = validator(2048, 20, 20, 400);
        assertThat(validator.validate(new MockMultipartFile("file", "C:\\fakepath\\proof.png", "image/png", image))
                .originalFilename()).isEqualTo("proof.png");
        assertStatus(400, () -> validator.validate(new MockMultipartFile("file", "bad\r\nname.png", "image/png", image)));
        assertStatus(400, () -> validator.validate(new MockMultipartFile("file", "proof:stream.png", "image/png", image)));
    }

    /** 检查校验失败具有预期HTTP状态，避免将服务异常误当输入拒绝。 */
    private void assertStatus(int status, org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
                exception -> assertThat(exception.getStatusCode().value()).isEqualTo(status));
    }
}
