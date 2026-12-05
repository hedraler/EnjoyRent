package com.enjoyrent.promotion.ranking;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@EnableScheduling
@ConditionalOnProperty(name="app.phase3.enabled", havingValue="true")
public class PostCooperationExpiry {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final PostRankEvents rank;
    public PostCooperationExpiry(JdbcTemplate db, TransactionTemplate tx, PostRankEvents rank) {
        this.db = db; this.tx = tx; this.rank = rank;
    }

    @Scheduled(fixedDelayString="${app.phase3.posts.expiry-delay-ms:30000}",
               initialDelayString="${app.phase3.posts.expiry-delay-ms:30000}")
    public void expireDue() {
        var due = db.queryForList("""
                SELECT id FROM cooperation WHERE status='ACTIVE' AND expires_at<=UTC_TIMESTAMP(3)
                ORDER BY expires_at,id LIMIT 100
                """, Long.class);
        for (long id : due) {
            tx.executeWithoutResult(s -> {
                // Publication, revocation and expiration serialize on the same property before touching a post.
                db.queryForObject("""
                        SELECT p.id FROM rental_property p WHERE p.id=(
                          SELECT u.property_id FROM rental_unit u JOIN cooperation c ON c.unit_id=u.id WHERE c.id=?)
                        FOR UPDATE
                        """, Long.class, id);
                if (db.update("""
                        UPDATE cooperation SET status='EXPIRED',version=version+1
                        WHERE id=? AND status='ACTIVE' AND expires_at<=UTC_TIMESTAMP(3)
                        """, id) == 1) rank.cooperationChanged(id);
            });
        }
    }
}
