package com.enjoyrent.identity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import org.springframework.test.context.DynamicPropertyRegistry;

/** 临时 HTTP 测试服务独享签名密钥、实名摘要密钥、文件目录与 Redis 命名空间。 */
public final class IsolatedHttpEnvironment {
    /** 禁止实例化仅负责注册测试环境的工具类。 */
    private IsolatedHttpEnvironment() {}

    /** 以关闭发券后台任务的默认设置注册隔离的 HTTP 测试环境。 */
    public static void configure(DynamicPropertyRegistry registry, Path root, String prefix) throws Exception {
        configure(registry,root,prefix,false);
    }

    /** 生成临时签名和实名摘要密钥，隔离上传目录及 Redis 键，并按场景决定是否运行发券任务。 */
    public static void configure(DynamicPropertyRegistry registry, Path root, String prefix, boolean couponWorker) throws Exception {
        var generator=KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair=generator.generateKeyPair();
        key(root,"private",pair.getPrivate().getEncoded());
        key(root,"public",pair.getPublic().getEncoded());
        var secret=new byte[32];
        new SecureRandom().nextBytes(secret);
        var owner=Files.write(root.resolve("owner.key"),secret);
        registry.add("server.address",()->"127.0.0.1");
        registry.add("app.auth.key-directory",root::toString);
        registry.add("app.owner.identity-key-file",owner::toString);
        registry.add("app.files.storage-root",()->root.resolve("uploads").toString());
        registry.add("app.auth.redis-namespace",()->prefix);
        registry.add("app.business-cache.redis-prefix",()->prefix+":cache:");
        registry.add("app.coupons.redis-prefix",()->prefix+":coupons:");
        registry.add("app.coupons.worker-enabled",()->couponWorker);
        registry.add("app.booking.jobs-enabled",()->false);
        registry.add("app.phase3.enabled",()->false);
        registry.add("app.phase4.enabled",()->false);
        registry.add("app.cache.property-events.enabled",()->false);
        // 数据源由 WalletTestDatabase 注入，无需开发账号。
        registry.add("spring.datasource.password",()->"unused-isolated-source");
    }

    /** 用指定密钥类型对应的 PEM 格式将签名密钥写入测试临时目录。 */
    private static void key(Path root,String kind,byte[] bytes) throws Exception {
        String type=kind.toUpperCase(Locale.ROOT)+" KEY";
        Files.writeString(root.resolve("jwt-"+kind+".pem"),"-----BEGIN "+type+"-----\n"
                +Base64.getMimeEncoder().encodeToString(bytes)+"\n-----END "+type+"-----\n");
    }
}
