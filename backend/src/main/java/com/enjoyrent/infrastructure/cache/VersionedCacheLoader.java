package com.enjoyrent.infrastructure.cache;

import java.time.Duration;
import java.util.List;

/** A region supplies its authoritative snapshot and Redis wire format. Its Spring bean name is the region name. */
public interface VersionedCacheLoader<T> {
    /** A null value means an existing but unavailable object. A missing database row has no snapshot. */
    record Snapshot<T>(long version, T value) {
        public Snapshot {
            if (version < 0) throw new IllegalArgumentException("版本必须为非负整数");
        }
    }

    /** Read in a new transaction on the primary, including when invoked by an after-commit callback. */
    Long currentVersion(long id);

    /** Read version and all content in one fresh primary snapshot. */
    Snapshot<T> load(long id);

    default boolean definitelyAbsent(long id) { return false; }

    Duration localTtl();
    long maximumWeight();
    default int weight(T value) { return 1; }

    /** Called for every fill, allowing the region to jitter its TTL. */
    Duration redisTtl();

    /** Empty for a Redis string; otherwise the complete ordered list of hash fields including the version. */
    default List<String> hashFields() { return List.of(); }

    List<String> encode(Snapshot<T> entry);

    /** Decode the stored version and value; return null for incomplete data or a mismatched object ID. */
    Snapshot<T> decode(long id, List<String> fields);
}
