package com.enjoyrent.catalog;

import com.enjoyrent.catalog.cache.PropertyCacheKeys;
import com.enjoyrent.catalog.cache.PropertyIdBloom;
import com.enjoyrent.catalog.cache.PropertyPublicLoader;
import com.enjoyrent.catalog.cache.PublicPropertyContent;
import com.enjoyrent.infrastructure.cache.BusinessCache;
import com.enjoyrent.infrastructure.cache.VersionedCacheLoader;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import java.util.Map;
import static org.mockito.Mockito.mock;

/** 仅装配数据库的事务测试使用同一公开投影和直接读取模式。 */
@TestConfiguration(proxyBeanMethods = false)
@Import(PropertyPublicLoader.class)
public class PropertyDirectCacheTestConfig {
    @Bean PropertyIdBloom noBloom() { return mock(PropertyIdBloom.class); }

    @Bean BusinessCache cache(VersionedCacheLoader<PublicPropertyContent> loader) {
        return new BusinessCache(Map.of(), Map.of(PropertyCacheKeys.PUBLIC, loader),
                mock(StringRedisTemplate.class), "catalog-direct-test:", 4, BusinessCache.Mode.DIRECT, false);
    }
}
