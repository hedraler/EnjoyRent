package com.enjoyrent.infrastructure.cache;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/** 一个资源类型的一代位图及其候选代。部分补录不改变已确认上界。 */
public class RedisIdBloom implements PropertyBloomIndex {
    private static final RedisScript<String> SCRIPT =
            RedisScript.of(new ClassPathResource("cache/id-bloom.lua"), String.class);
    private final StringRedisTemplate redis;
    private final List<String> keys;
    private final int bytes;
    private final int hashes;
    private final String layout;

    public RedisIdBloom(StringRedisTemplate redis, String prefix, int bytes, int hashes) {
        if (bytes < 1 || bytes > (16 << 20) || hashes < 1 || hashes > 16)
            throw new IllegalArgumentException("非法布隆位图容量或哈希次数");
        this.redis = redis;
        this.keys = List.of(prefix + ":meta", prefix + ":live", prefix + ":stage");
        this.bytes = bytes;
        this.hashes = hashes;
        this.layout = "mix64-v1:" + bytes + ":" + hashes;
    }

    /** 跨实例及重启保持固定的双哈希偏移；Lua 保留位图前 36 字节作为代签名。 */
    private void addOffsets(List<String> args, long id) {
        long first = mix64(id), stride = mix64(id ^ 0x9e3779b97f4a7c15L) | 1L;
        for (int i = 0; i < hashes; i++) args.add(Long.toString(Math.floorMod(first + stride * i, 8L * bytes)));
    }

    private static long mix64(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private List<String> args(String operation, String... tail) {
        var args = new ArrayList<>(List.of(operation, layout, Integer.toString(bytes)));
        Collections.addAll(args, tail);
        return args;
    }

    private String run(List<String> args) {
        String result = redis.execute(SCRIPT, keys, args.toArray());
        if (result == null) throw new IllegalStateException("缺少 Redis 位图操作结果");
        return result;
    }

    public Decision check(long id) {
        var args = args("check", Long.toString(id));
        addOffsets(args, id);
        return Decision.valueOf(run(args));
    }

    public void created(long id) {
        var args = args("created");
        addOffsets(args, id);
        run(args);
    }

    /** 在读候选上界及检查标记锁前固定代，防止旧扫描在导入旁路或重建之后发布。 */
    public Plan plan() {
        String result = run(args("plan", UUID.randomUUID().toString()));
        if ("PAUSED".equals(result)) return null;
        var fields = result.split("\\|", -1);
        if (fields.length != 4) throw new IllegalStateException("无效的 Redis 位图元数据");
        return new Plan(fields[0], fields[1], fields[2], fields[3].equals("1"));
    }

    public String prepare(Plan plan) {
        String result = run(args("prepare", plan.epoch(), plan.generation(), plan.high(), UUID.randomUUID().toString()));
        return result.length() == 36 ? result : null;
    }

    public boolean batch(Plan plan, String target, List<Long> ids) {
        var args = args("batch", plan.epoch(), plan.generation(), plan.high(), target);
        for (var id : ids) addOffsets(args, id);
        return "OK".equals(run(args));
    }

    public boolean publish(Plan plan, String target, long high) {
        return "OK".equals(run(args("publish", plan.epoch(), plan.generation(), plan.high(), target, Long.toString(high))));
    }

    /** 显式导入旧 ID 前让所有实例旁路，完成后用本次令牌恢复在线构建。 */
    public String pauseForImport() {
        String epoch = UUID.randomUUID().toString();
        if (!"OK".equals(run(args("pause", epoch)))) throw new IllegalStateException("已存在尚未结束的房源 ID 导入");
        return epoch;
    }

    public boolean resumeAfterImport(String epoch) {
        return "OK".equals(run(args("resume", epoch)));
    }
}
