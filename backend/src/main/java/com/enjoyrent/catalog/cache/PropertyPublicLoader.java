package com.enjoyrent.catalog.cache;

import com.enjoyrent.catalog.dto.CatalogContracts;
import com.enjoyrent.catalog.mapper.PropertyMapper;
import com.enjoyrent.infrastructure.cache.VersionedCacheLoader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.ValueInstantiationException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** 按房源 ID 获取最新已提交版本，并将公开投影编码为 Redis String。 */
@Component(PropertyCacheKeys.PUBLIC)
@RequiredArgsConstructor
public class PropertyPublicLoader implements VersionedCacheLoader<PublicPropertyContent> {
    private final PropertyMapper properties;
    private final PropertyIdBloom bloom;
    private final ObjectMapper json;

    /** 仅在房源编号布隆过滤器能够确定该编号不存在时跳过回源。 */
    @Override public boolean definitelyAbsent(long id) { return bloom.definitelyAbsent(id); }

    /** 在独立只读事务中查询主库版本，并将编号是否存在反馈给布隆过滤器。 */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Long currentVersion(long id) {
        Long version = properties.currentVersion(id);
        bloom.observePrimary(id, version != null);
        return version;
    }

    /** 同查可见性和内容快照。编号不存在时返回空，已下架时保留版本但不携带正文。 */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Snapshot<PublicPropertyContent> load(long id) {
        var row = properties.currentPublication(id);
        bloom.observePrimary(id, row != null);
        if (row == null) return null;
        if (!row.visible()) return new Snapshot<>(row.version(), null);
        return new Snapshot<>(row.version(), project(row, json));
    }

    /** 缓存详情、公开列表及个人收藏共享同一份脱敏投影，不向客户端传递完整的产权快照。 */
    public static PublicPropertyContent project(PropertyMapper.PublicationSnapshot row, ObjectMapper json) {
        if (!row.visible() || row.snapshotJson() == null) throw new IllegalStateException("缺少公开房源版本");
        var snapshot = json.readValue(row.snapshotJson(), CatalogContracts.Snapshot.class);
        var input = snapshot.input();
        return new PublicPropertyContent(row.id(), row.ownerUserId(), row.version(), row.revisionNumber(),
                input.rentalMode(), input.title(), input.province(), input.city(), input.district(), input.community(),
                input.description(), input.photoFileIds(), snapshot.units(), row.updatedAt());
    }

    /** 为本地公开房源副本设置五秒有效期。 */
    @Override public Duration localTtl() { return Duration.ofSeconds(5); }
    /** 限制本地房源缓存的总权重，按序列化字节估算容量。 */
    @Override public long maximumWeight() { return 16 * 1024 * 1024; }
    /** 以公开投影的 JSON 字节数计算单条房源的缓存权重。 */
    @Override public int weight(PublicPropertyContent content) { return json.writeValueAsBytes(content).length; }
    /** 将 Redis 有效期随机分散在 30 至 45 秒之间，减少同时失效的房源数量。 */
    @Override public Duration redisTtl() { return Duration.ofSeconds(ThreadLocalRandom.current().nextInt(30, 46)); }

    /** 把公开房源内容和版本序列化到同一个 JSON 字段。 */
    @Override public List<String> encode(Snapshot<PublicPropertyContent> entry) {
        return List.of(json.writeValueAsString(entry.value()));
    }

    /** 校验缓存内容的房源编号、版本及单元必填字段。格式错误或资料不完整时返回空，交由上层回源。 */
    @Override public Snapshot<PublicPropertyContent> decode(long id, List<String> fields) {
        if (fields.size() != 1) return null;
        PublicPropertyContent content;
        try {
            content = json.readValue(fields.getFirst(), PublicPropertyContent.class);
        } catch (StreamReadException | MismatchedInputException malformed) {
            return null;
        } catch (ValueInstantiationException invalid) {
            if (invalid.getCause() instanceof PublicPropertyContent.IncompleteList) return null;
            throw invalid;
        }
        if (content == null || content.id() != id || content.version() < 0 || content.ownerUserId() <= 0
                || content.revisionNumber() <= 0 || content.rentalMode() == null || content.title() == null
                || content.city() == null || content.district() == null || content.community() == null
                || content.description() == null || content.updatedAt() == null || content.units().isEmpty()
                || content.units().stream().anyMatch(unit -> unit.id() == null || unit.id() <= 0
                        || unit.name() == null || unit.code() == null || unit.area() == null
                        || unit.monthlyRentFen() <= 0)) return null;
        return new Snapshot<>(content.version(), content);
    }
}
