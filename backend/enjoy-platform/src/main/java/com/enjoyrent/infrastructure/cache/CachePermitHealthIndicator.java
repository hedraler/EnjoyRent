package com.enjoyrent.infrastructure.cache;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * 反映当前应用能否用主节点许可读写登录状态，避免把 Redis 连通误报为会话可用。
 * 与业务共用同一实例的许可判定，不签发新许可，也不将拓扑和恢复代写入公开响应。
 */
@Component("cachePermit")
public final class CachePermitHealthIndicator implements HealthIndicator {
    private final CacheMasterFence fence;

    /** 注入本应用管理登录命名空间的主节点许可校验器。 */
    public CachePermitHealthIndicator(CacheMasterFence fence) {
        this.fence = fence;
    }

    /** 仅直连测试配置无需主节点许可，其余环境必须实际核验通过。 */
    @Override
    public Health health() {
        boolean ready = !fence.managed() || fence.current().isPresent();
        return (ready ? Health.up() : Health.down()).build();
    }
}
