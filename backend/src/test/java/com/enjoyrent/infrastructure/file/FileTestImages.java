package com.enjoyrent.infrastructure.file;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

/**
 * 文件模块的测试图片生成工具，负责按指定格式和尺寸创建内存图片字节。
 * 供图片校验、存储及上传测试构造虚构输入，不读取真实身份证明或产权材料。
 */
public final class FileTestImages {
    /** 阻止实例化测试工具类。 */
    private FileTestImages() { }

    /** 生成指定格式和尺寸的简单图片字节，供格式、像素和存储测试使用。 */
    public static byte[] image(String format, int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0x336699);
        try (var output = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, format, output)) throw new IllegalStateException("测试图片格式不支持");
            return output.toByteArray();
        } finally { image.flush(); }
    }
}
