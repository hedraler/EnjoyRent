package com.enjoyrent.infrastructure.cache;

import io.netty.buffer.ByteBuf;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.LongCodec;
import org.redisson.misc.Hash;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Redisson classic 3.52.0, LongCodec, HighwayHash128. Physical layout assumptions are confined to this adapter. */
public final class RedissonPropertyBloom implements PropertyBloomIndex {
    private static final Logger log = LoggerFactory.getLogger(RedissonPropertyBloom.class);
    private static final String LAYOUT = "redisson-classic-3.52.0-long-highway128-v1";
    private static final RedisScript<String> SCRIPT = loadScript();
    private final Supplier<RedissonClient> client;
    private final CacheMasterFence fence;
    private final StringRedisTemplate redis;
    private final String prefix;
    private final List<String> keys;
    private final long capacity;
    private final double probability;
    private final long bits;
    private final int iterations;
    private final List<String> parameters;

    public RedissonPropertyBloom(Supplier<RedissonClient> client, CacheMasterFence fence, StringRedisTemplate redis,
                                 String cachePrefix, long capacity, double probability, Duration lease, Duration grace) {
        this(client, fence, redis, cachePrefix, capacity, probability, lease, grace, IdBloomReconciler.Dataset.PROPERTY);
    }

    public RedissonPropertyBloom(Supplier<RedissonClient> client, CacheMasterFence fence, StringRedisTemplate redis,
                                 String cachePrefix, long capacity, double probability, Duration lease, Duration grace,
                                 IdBloomReconciler.Dataset dataset) {
        this.client = client;
        this.fence = fence;
        this.redis = redis;
        this.capacity = capacity;
        this.probability = probability;
        prefix = (cachePrefix.endsWith(":") ? cachePrefix : cachePrefix + ":") + "{bf:" + dataset.namespace + ":v2}";
        keys = List.of(prefix + ":meta", prefix + ":build-lease", prefix + ":retired");
        if (capacity < 1 || !(probability > 0 && probability < 1) || lease.toMillis() < 1 || grace.toMillis() < 1)
            throw new IllegalArgumentException("非法房源过滤器容量、概率或租约");
        bits = (long) (-capacity * Math.log(probability) / (Math.log(2) * Math.log(2)));
        iterations = Math.max(1, (int) Math.round((double) bits / capacity * Math.log(2)));
        if (bits < 1 || bits > Integer.MAX_VALUE * 2L - 8 * 36L || iterations > 64)
            throw new IllegalArgumentException("房源过滤器布局超出可验证范围");
        parameters = List.of(prefix, LAYOUT, Long.toString(bits), Integer.toString(iterations),
                Long.toString(capacity), Double.toString(probability), Long.toString(lease.toMillis()), Long.toString(grace.toMillis()));
    }

    private static RedisScript<String> loadScript() {
        try {
            return RedisScript.of(CacheMasterFence.LUA_GUARD + "\n" +
                    new ClassPathResource("cache/redisson-property-bloom.lua").getContentAsString(StandardCharsets.UTF_8), String.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String execute(String op, List<String> args) {
        var permit = fence.current();
        if (permit.isEmpty()) return "UNTRUSTED";
        var p = permit.get();
        var input = new ArrayList<String>(3 + parameters.size() + args.size());
        input.add(op);
        input.add(p.runId());
        input.add(p.token());
        input.addAll(parameters);
        input.addAll(args);
        String result = redis.execute(SCRIPT, keys, input.toArray());
        return result == null ? "UNTRUSTED" : result;
    }

    private String execute(String op, String... args) { return execute(op, List.of(args)); }
    private RBloomFilter<Long> filter(String generation) {
        return client.get().getBloomFilter(prefix + ":gen:" + generation, LongCodec.INSTANCE);
    }

    private void offsets(List<String> args, long id) {
        ByteBuf bytes;
        try { bytes = LongCodec.INSTANCE.getValueEncoder().encode(id); }
        catch (IOException e) { throw new UncheckedIOException(e); }
        try {
            long[] hash = Hash.hash128(bytes);
            long value = hash[0];
            for (int i = 0; i < iterations; i++) {
                args.add(Long.toString((value & Long.MAX_VALUE) % bits));
                value += hash[(i + 1) % 2];
            }
        } finally { bytes.release(); }
    }

    @Override public Decision check(long id) {
        if (id <= 0) return Decision.UNREADY;
        String read = execute("read", Long.toString(id));
        String[] target = read.split("\\|", -1);
        if (target.length != 2) return decision(read);
        if (filter(target[1]).contains(id)) return Decision.POSSIBLE;
        var args = new ArrayList<>(List.of(target[0], target[1], Long.toString(id)));
        offsets(args, id);
        return decision(execute("negative", args));
    }

    private Decision decision(String result) {
        return switch (result) {
            case "ABSENT" -> Decision.ABSENT;
            case "OUTSIDE" -> Decision.OUTSIDE;
            case "PAUSED" -> Decision.PAUSED;
            case "POSSIBLE" -> Decision.POSSIBLE;
            default -> Decision.UNREADY;
        };
    }

    @Override public void created(long id) { confirmCreated(id); }

    /** Caller has checked the committed creation fact on the MySQL primary. A collision is a valid positive result. */
    public boolean confirmCreated(long id) {
        if (id <= 0) return false;
        for (int attempt = 0; attempt < 2; attempt++) {
            String[] t = execute("targets").split("\\|", -1);
            if (t.length != 4) return false;
            if (!t[1].isEmpty()) filter(t[1]).add(id);
            if (t[3].equals("1")) filter(t[2]).add(id);
            if (t[1].isEmpty() || (!t[2].isEmpty() && !t[3].equals("1"))) return false;
            var args = new ArrayList<>(List.of(t[0], t[1], t[2]));
            offsets(args, id);
            if ("OK".equals(execute("confirm", args))) return true;
        }
        return false;
    }

    @Override public Plan plan() {
        String result = execute("plan", UUID.randomUUID().toString());
        if (!result.equals("UNTRUSTED")) {
            try { collectRetired(); }
            catch (RuntimeException e) { log.warn("退休过滤器将在下一轮重试清理", e); }
        }
        String[] fields = result.split("\\|", -1);
        return fields.length == 4 ? new Plan(fields[0], fields[1], fields[2], fields[3].equals("1")) : null;
    }

    private List<String> arguments(Plan p, String target) {
        return new ArrayList<>(List.of(p.epoch(), p.generation(), p.high(), target));
    }

    @Override public String prepare(Plan p) {
        String generation = UUID.randomUUID().toString();
        var args = arguments(p, generation);
        if (!"OK".equals(execute("prepare", args))) return null;
        boolean ready = false;
        try {
            RBloomFilter<Long> candidate = filter(generation);
            ready = candidate.tryInit(capacity, probability)
                    && candidate.getSize() == bits && candidate.getHashIterations() == iterations
                    && "OK".equals(execute("init", args));
            return ready ? generation : null;
        } finally { if (!ready) abandon(generation); }
    }

    @Override public boolean batch(Plan p, String target, List<Long> ids) {
        if (ids.isEmpty()) return true;
        filter(target).add(ids);
        var args = arguments(p, target);
        args.add(Long.toString(ids.getLast()));
        ids.forEach(id -> offsets(args, id));
        return "OK".equals(execute("batch", args));
    }

    @Override public boolean publish(Plan p, String target, long high) {
        var args = arguments(p, target);
        args.add(Long.toString(high));
        return "OK".equals(execute("publish", args));
    }

    public void abandon(String generation) { execute("abandon", generation); }

    public void collectRetired() {
        String list = execute("garbage");
        if (list.isEmpty() || list.equals("UNTRUSTED")) return;
        for (String g : list.split("\\|")) {
            if ("OK".equals(execute("collect", g))) {
                filter(g).delete();
                execute("collected", g);
            }
        }
    }

    @Override public String pauseForImport() {
        plan();
        String token = UUID.randomUUID().toString();
        if (!"OK".equals(execute("pause", token))) throw new IllegalStateException("无法暂停当前房源过滤器");
        return token;
    }

    @Override public boolean resumeAfterImport(String token) { return "OK".equals(execute("resume", token)); }
}
