package com.enjoyrent.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 以 Spring Bean 名称注册一个缓存区域。T 是本机缓存、Redis 解码和业务回源共用的 DTO 类型。
 */
public interface BusinessCacheLoader<T> {

    /** 为本区域设置本机缓存的容量和过期策略。 */
    Caffeine<? super String, ? super T> localPolicy();

    /** 校验第一个冒号之后的完整标识，非法时抛出 IllegalArgumentException。 */
    void validateEntryKey(String entryKey);

    /** 用区域自己的格式解码 Redis 数据，键不存在或字段不完整时返回 null。 */
    T readRedis(StringRedisTemplate redis, String redisKey);

    /** 按业务标识查询已提交的数据。回源异常直接传给调用方，null 不缓存。 */
    T loadSource(String entryKey);

    /** 使用本区域的格式和 TTL 原子回填物理键。 */
    void writeRedis(StringRedisTemplate redis, String redisKey, T value);
}
