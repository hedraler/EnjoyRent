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

    @Override public boolean definitelyAbsent(long id) { return bloom.definitelyAbsent(id); }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Long currentVersion(long id) {
        Long version = properties.currentVersion(id);
        bloom.observePrimary(id, version != null);
        return version;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public Snapshot<PublicPropertyContent> load(long id) {
        var row = properties.currentPublication(id);
        bloom.observePrimary(id, row != null);
        if (row == null) return null;
        if (!row.visible()) return new Snapshot<>(row.version(), null);
        if (row.snapshotJson() == null) throw new IllegalStateException("房源版本缺失");
        var snapshot = json.readValue(row.snapshotJson(), CatalogContracts.Snapshot.class);
        var input = snapshot.input();
        var content = new PublicPropertyContent(id, row.ownerUserId(), row.version(), row.revisionNumber(),
                input.rentalMode(), input.title(), input.province(), input.city(), input.district(), input.community(),
                input.description(), input.photoFileIds(), snapshot.units(), row.updatedAt());
        return new Snapshot<>(row.version(), content);
    }

    @Override public Duration localTtl() { return Duration.ofSeconds(5); }
    @Override public long maximumWeight() { return 16 * 1024 * 1024; }
    @Override public int weight(PublicPropertyContent content) { return json.writeValueAsBytes(content).length; }
    @Override public Duration redisTtl() { return Duration.ofSeconds(ThreadLocalRandom.current().nextInt(30, 46)); }

    @Override public List<String> encode(Snapshot<PublicPropertyContent> entry) {
        return List.of(json.writeValueAsString(entry.value()));
    }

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
