package com.enjoyrent.infrastructure.shard;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

/** 共享读锁与迁移的独占锁互斥。分片映射禁止用客户端输入构造。 */
@Component
@RequiredArgsConstructor
public class UserShards {
    public enum Table { social_notification, user_property_view, user_post_view }
    private final JdbcTemplate db;
    public static int bucket(long user) {
        if(user<=0)throw new IllegalArgumentException("缺少分片键");
        try {
            return Byte.toUnsignedInt(MessageDigest.getInstance("SHA-256")
                    .digest(Long.toString(user).getBytes(StandardCharsets.US_ASCII))[0]);
        } catch(NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public String table(Table table,long user) {
        int id=db.queryForObject("SELECT partition_id FROM shard_map WHERE relation_name=? AND bucket=? FOR SHARE",
                Integer.class,table.name(),bucket(user));
        if(id<0 || id>3)throw new IllegalStateException("未知映射");
        return table.name()+"_0"+id;
    }
}
