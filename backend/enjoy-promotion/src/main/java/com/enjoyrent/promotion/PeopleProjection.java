package com.enjoyrent.promotion;

import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.transport.*;
import java.sql.Timestamp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Slf4j
@Component
@RequiredArgsConstructor
public class PeopleProjection implements FactHandler {
    private final JdbcTemplate db;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private final ObjectMapper json;
    private final InternalClient client;
    private PublicProfileSync sync;
    @jakarta.annotation.PostConstruct
    void init(){sync=new PublicProfileSync(json,client,this::upsert);}
    public boolean accepts(String source,String type){return sync.accepts(source,type);}
    public void apply(DomainOutbox.Fact fact){sync.apply(fact);}
    @Scheduled(initialDelay=250,fixedDelay=12000)
    public void bootstrap(){sync.bootstrap();}

    private void upsert(PublicIdentity u) {
        db.update((dialect.postgres() ? """
            INSERT INTO author_card(id,username,display_name,bio,avatar_file_id,enabled,owner_role,creator_role,created_at,revision)
            VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET username=EXCLUDED.username, display_name=EXCLUDED.display_name, bio=EXCLUDED.bio, avatar_file_id=EXCLUDED.avatar_file_id, enabled=EXCLUDED.enabled, owner_role=EXCLUDED.owner_role, creator_role=EXCLUDED.creator_role, created_at=EXCLUDED.created_at, revision=EXCLUDED.revision WHERE EXCLUDED.revision>author_card.revision
            """ : """
            INSERT INTO author_card(id,username,display_name,bio,avatar_file_id,enabled,owner_role,creator_role,created_at,revision)
            VALUES(?,?,?,?,?,?,?,?,?,?) AS newer ON DUPLICATE KEY UPDATE
            username=IF(newer.revision>author_card.revision,newer.username,author_card.username),
            display_name=IF(newer.revision>author_card.revision,newer.display_name,author_card.display_name),
            bio=IF(newer.revision>author_card.revision,newer.bio,author_card.bio),
            avatar_file_id=IF(newer.revision>author_card.revision,newer.avatar_file_id,author_card.avatar_file_id),
            enabled=IF(newer.revision>author_card.revision,newer.enabled,author_card.enabled),
            owner_role=IF(newer.revision>author_card.revision,newer.owner_role,author_card.owner_role),
            creator_role=IF(newer.revision>author_card.revision,newer.creator_role,author_card.creator_role),
            created_at=IF(newer.revision>author_card.revision,newer.created_at,author_card.created_at),
            revision=GREATEST(author_card.revision,newer.revision)
            """),u.userId(),u.username(),u.displayName(),u.bio(),u.avatarFileId(),u.enabled(),
                u.roles().contains("OWNER"),u.roles().contains("CREATOR"),Timestamp.from(u.joinedAt()),u.revision());
    }
}
