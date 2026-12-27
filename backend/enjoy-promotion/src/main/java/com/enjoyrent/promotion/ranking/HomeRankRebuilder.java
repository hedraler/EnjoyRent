package com.enjoyrent.promotion.ranking;

import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jmx.export.annotation.ManagedOperation;
import org.springframework.jmx.export.annotation.ManagedResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Slf4j
@ManagedResource(objectName="com.enjoyrent.cache:type=HomeRank")
@ConditionalOnProperty(name="app.phase3.enabled",havingValue="true")
public class HomeRankRebuilder {
    private final org.springframework.beans.factory.ObjectProvider<com.enjoyrent.infrastructure.worker.WorkerLease> leases;
    private final HomeRankStore store;
    private final HomeRankQuery query;
    private final JdbcTemplate jdbc;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private final TransactionTemplate tx;
    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("rank-rebuild").factory());
    @Value("${app.phase3.rank.maintenance-enabled:true}") private boolean maintenance;

    public HomeRankRebuilder(com.enjoyrent.common.business.DatabaseDialect dialect, HomeRankStore store, HomeRankQuery query, JdbcTemplate jdbc, PlatformTransactionManager manager,
                             org.springframework.beans.factory.ObjectProvider<com.enjoyrent.infrastructure.worker.WorkerLease> leases) {
        this.leases=leases;
        this.dialect=dialect;
        this.store=store; this.query=query; this.jdbc=jdbc; tx=new TransactionTemplate(manager);
    }

    // Called synchronously in the source transaction, including when the Broker or Redis is down.
    @EventListener
    public void track(DomainOutbox.Recorded event) {
        if (event.channel()!=DomainOutbox.Channel.POST) return;
        if (generation("FOR SHARE") != null) {
            jdbc.update((dialect.postgres()
                ? "INSERT INTO home_rank_dirty(post_id) VALUES(?) ON CONFLICT(post_id) DO UPDATE SET post_id=EXCLUDED.post_id"
                : "INSERT INTO home_rank_dirty(post_id) VALUES(?) ON DUPLICATE KEY UPDATE post_id=post_id"),event.id());
        }
    }
    private String generation(String lock) {
        return jdbc.queryForObject("SELECT generation FROM home_rank_build WHERE singleton=1 "+lock,String.class);
    }

    @Scheduled(fixedDelayString="${app.phase3.rank.check-ms:15000}")
    public void maintain() {
        if (!maintenance || !running.compareAndSet(false,true)) return;
        worker.execute(() -> {
            try {
                if (store.page("",0,1)==null) rebuild();
                else retireAbandonedBuild();
            }
            catch (RuntimeException failure) { log.warn("POST_RANK_REBUILD_DEFERRED",failure); }
            finally { running.set(false); }
        });
    }

    private void retireAbandonedBuild() {
        // A builder can disappear after its lease expires or after the Redis switch but before DB commit.
        // Recheck under the same lock used to start builds before disabling its dirty journal.
        String observed=generation("");
        if (observed!=null && store.building(observed)) return;
        tx.executeWithoutResult(status -> {
            String current=generation("FOR UPDATE");
            if (current!=null) {
                if (!current.equals(observed) || store.building(current)) return;
                jdbc.update("UPDATE home_rank_build SET generation=NULL WHERE singleton=1");
            }
            jdbc.update((dialect.postgres()
                ? "DELETE FROM home_rank_dirty WHERE post_id IN (SELECT post_id FROM home_rank_dirty ORDER BY post_id LIMIT 128 FOR UPDATE)"
                : "DELETE FROM home_rank_dirty ORDER BY post_id LIMIT 128"));
        });
    }

    @ManagedOperation
    public boolean rebuild() {
        var lease=leases.getObject();
        lease.require();
        String id=UUID.randomUUID().toString();
        boolean started = Boolean.TRUE.equals(tx.execute(status -> {
            generation("FOR UPDATE");
            if (!store.begin(id)) return false;
            // Dirty rows from an interrupted build are safe to replay into the replacement generation.
            jdbc.update("UPDATE home_rank_build SET generation=? WHERE singleton=1",id);
            return true;
        }));
        if (!started) return false;
        long high = jdbc.queryForObject("SELECT COALESCE(MAX(id),0) FROM community_post",Long.class);
        long cursor=0;
        while (cursor<high && !Thread.currentThread().isInterrupted()) {
            lease.require();
            var batch=jdbc.queryForList("SELECT id FROM community_post WHERE id>? AND id<=? ORDER BY id LIMIT 128",
                    Long.class,cursor,high);
            if (batch.isEmpty()) break;
            for (long post : batch) if (!store.write(id,query.score(post))) return false;
            cursor=batch.getLast();
        }
        // Final publication and all source commits use the same database lock. Catch-up never depends on MQ offsets.
        while (!Thread.currentThread().isInterrupted()) {
            lease.require();
            var batch = jdbc.queryForList("SELECT post_id FROM home_rank_dirty ORDER BY post_id LIMIT 64",Long.class);
            for (long post : batch) {
                boolean valid=Boolean.TRUE.equals(tx.execute(status -> {
                    if (!id.equals(generation("FOR SHARE"))) return false;
                    var locked=jdbc.queryForList("SELECT post_id FROM home_rank_dirty WHERE post_id=? FOR UPDATE",Long.class,post);
                    if (locked.isEmpty()) return true;
                    if (!store.write(id,query.score(post))) return false;
                    jdbc.update("DELETE FROM home_rank_dirty WHERE post_id=?",post);
                    return true;
                }));
                if (!valid) return false;
            }
            if (!batch.isEmpty()) continue;
            Boolean switched=tx.execute(status -> {
                if (!id.equals(generation("FOR UPDATE"))) return false;
                if (!jdbc.queryForList("SELECT post_id FROM home_rank_dirty LIMIT 1",Long.class).isEmpty()) return null;
                String previous=jdbc.queryForObject("SELECT published_generation FROM home_rank_build WHERE singleton=1",String.class);
                lease.require();
                if (!store.publish(id,previous)) return false;
                jdbc.update("UPDATE home_rank_build SET generation=NULL,published_generation=? WHERE singleton=1",id);
                return true;
            });
            if (switched!=null) return switched;
        }
        return false;
    }
    @PreDestroy public void close() { worker.shutdownNow(); }
}
