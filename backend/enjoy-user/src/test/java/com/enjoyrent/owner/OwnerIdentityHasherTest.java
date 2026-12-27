package com.enjoyrent.owner;

import com.enjoyrent.owner.dto.OwnerContracts;
import com.enjoyrent.owner.service.OwnerIdentityHasher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;

/** 产权人身份摘要的独立测试，验证规范化、密钥隔离、输入限制及敏感字段隐藏。不访问数据库、真实材料或开发密钥。 */
class OwnerIdentityHasherTest {
    @TempDir Path directory;

    /** 相同虚构号码在大小写与首尾空格变化后仍产生同一摘要，输出不包含号码。 */
    @Test
    void normalizesNumberAndProducesStableKeyedDigest() throws Exception {
        Path key=directory.resolve("key");Files.write(key,new byte[32]);var hasher=new OwnerIdentityHasher(key.toString());
        String first=hasher.hash("00000000000000000x");
        assertThat(first).hasSize(64).isEqualTo(hasher.hash(" 00000000000000000X ")).doesNotContain("00000000000000000");
    }

    /** 独立环境使用不同密钥时摘要不同，避免把无密钥哈希当作身份保护。 */
    @Test
    void differentKeysProduceDifferentDigests() throws Exception {
        Path one=directory.resolve("one"),two=directory.resolve("two");byte[] other=new byte[32];other[0]=1;
        Files.write(one,new byte[32]);Files.write(two,other);
        assertThat(new OwnerIdentityHasher(one.toString()).hash("000000000000000000"))
                .isNotEqualTo(new OwnerIdentityHasher(two.toString()).hash("000000000000000000"));
    }

    /** 非法格式及错误长度密钥被拒绝，审核请求的字符串展示不会输出号码。 */
    @Test
    void rejectsInvalidConfigurationAndRedactsReviewIdentity() throws Exception {
        Path key=directory.resolve("key");Files.write(key,new byte[32]);var hasher=new OwnerIdentityHasher(key.toString());
        assertThatThrownBy(()->hasher.hash("invalid")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(new OwnerContracts.Review(true,"测试","000000000000000000").toString()).doesNotContain("000000000000000000");
        Files.write(key,new byte[16]);assertThatThrownBy(()->new OwnerIdentityHasher(key.toString())).isInstanceOf(IllegalArgumentException.class);
    }
}
