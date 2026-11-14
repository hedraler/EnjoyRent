import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyPairGenerator;
import java.util.Base64;

/**
 * 本机开发用JWT密钥生成工具，负责生成3072位RSA密钥对并以PEM格式写入被Git忽略的本地目录。
 * 仅在显式运行时执行，已有密钥文件时拒绝覆盖；应用启动配置负责加载密钥，不调用本工具自动生成。
 * 从项目根执行：java infra/scripts/GenerateJwtKeys.java。
 */
public class GenerateJwtKeys {
    /**
     * 生成本地开发用3072位RSA公私钥并写入被Git忽略的目录，已有密钥文件时拒绝覆盖。
     *
     * @param args 命令行参数，当前脚本不使用
     * @throws Exception 已有密钥、密钥生成或文件写入失败
     */
    public static void main(String[] args) throws Exception {
        Path directory = Path.of(".local", "keys");
        Files.createDirectories(directory);
        Path privateFile = directory.resolve("jwt-private.pem");
        Path publicFile = directory.resolve("jwt-public.pem");
        if (Files.exists(privateFile) || Files.exists(publicFile)) {
            throw new IllegalStateException("密钥文件已存在，不覆盖；轮换密钥需另行安排");
        }
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072);
        var pair = generator.generateKeyPair();
        write(privateFile, "PRIVATE KEY", pair.getPrivate().getEncoded());
        write(publicFile, "PUBLIC KEY", pair.getPublic().getEncoded());
        var permissions = Files.getFileAttributeView(privateFile,
                java.nio.file.attribute.PosixFileAttributeView.class);
        if (permissions != null) {
            Files.setPosixFilePermissions(privateFile,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
        System.out.println("本地RSA密钥已生成：.local/keys（未输出密钥内容）");
    }

    /**
     * 将DER编码的密钥转换为标准PEM文本，以仅新建方式写入文件，避免覆盖已有密钥。
     *
     * @param file 目标密钥文件
     * @param type PEM头尾类型
     * @param bytes DER编码的密钥字节
     * @throws Exception 文件已经存在或写入失败
     */
    private static void write(Path file, String type, byte[] bytes) throws Exception {
        String body = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(bytes);
        Files.writeString(file, "-----BEGIN " + type + "-----\n" + body
                + "\n-----END " + type + "-----\n", StandardCharsets.US_ASCII,
                StandardOpenOption.CREATE_NEW);
    }
}
