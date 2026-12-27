package com.enjoyrent.catalog.cache;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.cache.VersionedCacheLoader.Snapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 一次一致性读取得版本和三个总数，调用方决定使用新快照或当前写事务。 */
@Repository
@RequiredArgsConstructor
public class PropertyStatsStore {
    private final BusinessStore db;
    private static final String VERSION_FROM = """
             FROM (SELECT ? id) r LEFT JOIN property_stats_version v ON v.property_id=r.id
            """;
    private static final String VERSION_FROM_PG = """
             FROM (SELECT CAST(? AS bigint) id) r LEFT JOIN property_stats_version v ON v.property_id=r.id
            """;

    public Long version(long id) {
        var row = db.one("SELECT COALESCE(v.version,0) stats_version " + db.sql(VERSION_FROM,VERSION_FROM_PG), id);
        return row == null ? null : row.number("stats_version");
    }

    public Snapshot<PropertyStats> counts(long id) {
        var row = db.one("""
                SELECT COALESCE(v.version,0) stats_version,
                    (SELECT COUNT(*) FROM property_post_like l WHERE l.property_id=r.id) likes,
                    (SELECT COUNT(*) FROM property_post_favorite f WHERE f.property_id=r.id) favorites,
                    (SELECT COUNT(*) FROM property_post_comment c WHERE c.property_id=r.id AND c.deleted=FALSE) comments
                """ + db.sql(VERSION_FROM,VERSION_FROM_PG), id);
        return row == null ? null : new Snapshot<>(row.number("stats_version"),
                new PropertyStats(row.number("likes"), row.number("favorites"), row.number("comments")));
    }

    /** 调用方已锁定房源且确认有实际变化；版本与业务变更一起提交或回滚。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public long advance(long propertyId) {
        db.update((db.postgres() ? """
                INSERT INTO property_stats_version(property_id,version) VALUES(?,1)
                ON CONFLICT(property_id) DO UPDATE SET version=property_stats_version.version+1
                """ : """
                INSERT INTO property_stats_version(property_id,version) VALUES(?,1)
                ON DUPLICATE KEY UPDATE version=version+1
                """), propertyId);
        return db.count("SELECT version FROM property_stats_version WHERE property_id=?", propertyId);
    }
}
