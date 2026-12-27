package com.enjoyrent.promotion.ranking;

import com.enjoyrent.infrastructure.cache.BusinessCache;
import com.enjoyrent.infrastructure.cache.CacheMasterFence;
import com.enjoyrent.infrastructure.cache.IdBloomReconciler;
import com.enjoyrent.infrastructure.cache.PropertyBloomIndex;
import com.enjoyrent.infrastructure.cache.RedissonPropertyBloom;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jmx.export.annotation.ManagedOperation;
import org.springframework.jmx.export.annotation.ManagedResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import java.time.Duration;
import java.util.function.Supplier;
import static com.enjoyrent.common.business.BusinessRules.missing;

/** Only the public primary-key post endpoint may short-circuit an atomically verified negative. */
@Component
@ManagedResource(objectName="com.enjoyrent.cache:type=PostIdBloom")
@ConditionalOnProperty(name="app.phase3.enabled", havingValue="true")
public class PostIdBloom {
    private static final Logger log = LoggerFactory.getLogger(PostIdBloom.class);
    private final RedissonPropertyBloom index;
    private final IdBloomReconciler reconciler;
    private final BusinessCache cache;
    private final boolean maintenance, enforce;
    public PostIdBloom(ObjectProvider<RedissonClient> clients, CacheMasterFence fence, StringRedisTemplate redis,
                       JdbcTemplate db, PlatformTransactionManager tx, BusinessCache cache,
                       @Value("${app.business-cache.redis-prefix:enjoy-rent:biz:v1:}") String prefix,
                       @Value("${app.phase3.posts.bloom-capacity:100000}") long capacity,
                       @Value("${app.phase3.posts.bloom-probability:0.01}") double probability,
                       @Value("${app.phase3.posts.bloom-batch-size:256}") int batch,
                       @Value("${app.phase3.posts.bloom-maintenance-enabled:true}") boolean maintenance,
                       @Value("${app.phase3.posts.bloom-enforce:true}") boolean enforce) {
        this.cache = cache;
        this.maintenance = maintenance;
        this.enforce = enforce;
        index = new RedissonPropertyBloom(clients::getObject, fence, redis, prefix, capacity, probability,
                 Duration.ofMinutes(30), Duration.ofMinutes(10), IdBloomReconciler.Dataset.POST);
        reconciler = new IdBloomReconciler(IdBloomReconciler.Dataset.POST, index, db, tx, batch);
    }

    public <T> T read(long id, Supplier<T> query) {
        if (enforce) {
            PropertyBloomIndex.Decision decision;
            try { decision = index.check(id); }
            catch (RuntimeException unavailable) { decision = PropertyBloomIndex.Decision.UNREADY; }
            if (decision == PropertyBloomIndex.Decision.ABSENT) throw missing();
        }
        return cache.readPublicPrimary(query);
    }

    @Scheduled(fixedDelayString="${app.phase3.posts.bloom-interval-ms:60000}")
    public void maintain() {
        if (maintenance) reconcile();
    }

    @ManagedOperation public boolean reconcile() { return reconciler.run(false); }
    @ManagedOperation public boolean rebuild() { return reconciler.run(true); }
    @ManagedOperation public String pauseForImport() { return index.pauseForImport(); }
    @ManagedOperation public boolean resumeAfterImport(String token) { return index.resumeAfterImport(token); }

    public boolean confirm(long id) {return index.confirmCreated(id);}
}
