package com.enjoyrent.promotion.ranking;

import com.enjoyrent.catalog.service.PropertyService.PublicStateChanged;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Updates the revision and records the event while the source transaction holds its business locks. */
@Service
@ConditionalOnProperty(name="app.phase3.enabled", havingValue="true")
@Transactional(propagation=Propagation.MANDATORY)
public class PostRankEvents {
    public static final String CREATED = "POST_CREATED";
    public static final String CHANGED = "POST_RANK_CHANGED";
    private final JdbcTemplate db;
    private final DomainOutbox outbox;
    public PostRankEvents(JdbcTemplate db, DomainOutbox outbox) { this.db = db; this.outbox = outbox; }

    public void created(long id) { record(id, 1, CREATED); }

    public void changed(long id) {
        if (db.update("UPDATE community_post SET rank_version=rank_version+1 WHERE id=?", id) != 1)
            throw new IllegalStateException("排行事件找不到帖子 " + id);
        long version = db.queryForObject("SELECT rank_version FROM community_post WHERE id=?", Long.class, id);
        record(id, version, CHANGED);
    }

    private void record(long id, long version, String type) {
        outbox.record(type + "_" + id + "_" + version, type, "POST", id, version,
                Map.of("version", version), DomainOutbox.Channel.POST, null);
    }

    public void cooperationChanged(long id) {
        db.queryForList("SELECT id FROM community_post WHERE cooperation_id=? ORDER BY id", Long.class, id)
                .forEach(this::changed);
    }

    public void unitChanged(long id) {
        db.queryForList("""
                SELECT p.id FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id
                WHERE c.unit_id=? ORDER BY p.id
                """, Long.class, id).forEach(this::changed);
    }

    @EventListener
    public void propertyChanged(PublicStateChanged event) {
        db.queryForList("""
                SELECT p.id FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id
                JOIN rental_unit u ON u.id=c.unit_id WHERE u.property_id=? ORDER BY p.id
                """, Long.class, event.propertyId()).forEach(this::changed);
    }
}
