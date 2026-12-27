package com.enjoyrent.infrastructure.cache;

import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Publishes coverage only after all older allocations have committed and a fresh primary snapshot was scanned. */
public final class IdBloomReconciler {
    public enum Dataset {
        PROPERTY("rental_property", "property"), POST("community_post", "post");
        final String table;
        final String namespace;
        Dataset(String table, String namespace) { this.table = table; this.namespace = namespace; }
    }
    private final Dataset dataset;
    private final PropertyBloomIndex bitmap;
    private final JdbcTemplate db;
    private final TransactionTemplate barrier, snapshot;
    private final int batchSize;
    private final LongAdder conflicts = new LongAdder();
    private volatile long lag;

    public IdBloomReconciler(Dataset dataset, PropertyBloomIndex bitmap, JdbcTemplate db,
                             PlatformTransactionManager tx, int batchSize) {
        if (batchSize < 1 || batchSize > 1024) throw new IllegalArgumentException("非法 ID 扫描批量");
        this.dataset = dataset;
        this.bitmap = bitmap;
        this.db = db;
        this.batchSize = batchSize;
        barrier = new TransactionTemplate(tx);
        barrier.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        snapshot = new TransactionTemplate(tx);
        snapshot.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshot.setReadOnly(true);
    }

    public boolean run(boolean rebuild) {
        var plan = bitmap.plan();
        if (plan == null) return false;
        long high = snapshot.execute(s -> db.queryForObject("SELECT COALESCE(MAX(id),0) FROM " + dataset.table, Long.class));
        lag = Math.max(0, high - plan.confirmedHigh());
        boolean full = rebuild || !plan.healthy();
        if (!full && high <= plan.confirmedHigh()) return true;
        try {
            barrier.executeWithoutResult(s -> db.queryForObject(
                    "SELECT resource_name FROM maintenance_gate WHERE resource_name=? FOR UPDATE NOWAIT", String.class, dataset.table));
        } catch (DataAccessException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && sql.getErrorCode() == 3572) {
                    conflicts.increment();
                    return false;
                }
            }
            throw e;
        }
        String target = full ? bitmap.prepare(plan) : plan.generation();
        if (target == null) return false;
        boolean published = false;
        try {
            long low = full ? 0 : plan.confirmedHigh();
            boolean complete = snapshot.execute(s -> scan(plan, target, low, high));
            published = complete && bitmap.publish(plan, target, high);
            if (published) lag = 0;
            return published;
        } finally {
            if (!published && full && bitmap instanceof RedissonPropertyBloom redisson) redisson.abandon(target);
        }
    }

    private boolean scan(PropertyBloomIndex.Plan plan, String target, long last, long high) {
        while (last < high) {
            if (Thread.currentThread().isInterrupted()) return false;
            List<Long> rows = db.queryForList("SELECT id FROM " + dataset.table + " WHERE id>? AND id<=? ORDER BY id LIMIT ?",
                    Long.class, last, high, batchSize);
            if (rows.isEmpty()) break;
            if (!bitmap.batch(plan, target, rows)) return false;
            last = rows.getLast();
        }
        return true;
    }
    public long lockConflicts() { return conflicts.sum(); }
    public long observedLag() { return lag; }
}
