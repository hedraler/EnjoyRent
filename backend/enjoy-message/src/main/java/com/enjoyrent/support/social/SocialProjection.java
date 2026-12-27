package com.enjoyrent.support.social;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.infrastructure.shard.UserShards;
import com.enjoyrent.transport.Display;
import java.sql.Timestamp;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class SocialProjection implements FactHandler {
    private final BusinessStore db;
    private final UserShards shards;
    private final ObjectMapper json;

    @Override
    public boolean accepts(String source,String type) {
        return source.equals("promotion") && Set.of("FollowChanged","CommentChanged","PropertyInteraction").contains(type)
                || source.equals("property") && type.equals("HomeChanged");
    }
    @Override
    public void apply(DomainOutbox.Fact fact) {
        switch (fact.type()) {
            case "HomeChanged" -> home(json.treeToValue(fact.payload(),Display.Home.class));
            case "CommentChanged" -> comment(json.treeToValue(fact.payload(),Display.Comment.class));
            case "FollowChanged" -> {
                var current=json.treeToValue(fact.payload(),Display.Follow.class);
                follow(current);
                // 收到取关后才到达的旧关注仍是一条历史动作。显示关系按最新版本取。
                if(current.active())deliver(fact,new SocialActivity(SocialActivity.Action.FOLLOW,true,
                        current.from(),current.to(),null,null,null));
            }
            case "PropertyInteraction" -> deliver(fact,json.treeToValue(fact.payload(),SocialActivity.class));
            default -> throw new IllegalArgumentException();
        }
    }
    void home(Display.Home h) {
        db.update((db.postgres() ? """
            INSERT INTO home_card(property_id,revision,visible,title,photo_id) VALUES(?,?,?,?,?)
            ON CONFLICT(property_id) DO UPDATE SET visible=EXCLUDED.visible, title=EXCLUDED.title, photo_id=EXCLUDED.photo_id, revision=EXCLUDED.revision WHERE EXCLUDED.revision>home_card.revision
            """ : """
            INSERT INTO home_card(property_id,revision,visible,title,photo_id) VALUES(?,?,?,?,?) AS incoming
            ON DUPLICATE KEY UPDATE
            visible=IF(incoming.revision>home_card.revision,incoming.visible,home_card.visible),
            title=IF(incoming.revision>home_card.revision,incoming.title,home_card.title),
            photo_id=IF(incoming.revision>home_card.revision,incoming.photo_id,home_card.photo_id),
            revision=GREATEST(home_card.revision,incoming.revision)
            """),h.id(),h.version(),h.visible(),h.visible()?h.title():null,h.visible()?h.photo():null);
    }
    void comment(Display.Comment c) {
        db.update((db.postgres() ? """
            INSERT INTO comment_card(comment_id,property_id,revision,reply_author_id,deleted,body)
            VALUES(?,?,?,?,?,?) ON CONFLICT(comment_id) DO UPDATE SET reply_author_id=EXCLUDED.reply_author_id, deleted=EXCLUDED.deleted, body=EXCLUDED.body, revision=EXCLUDED.revision WHERE EXCLUDED.revision>comment_card.revision
            """ : """
            INSERT INTO comment_card(comment_id,property_id,revision,reply_author_id,deleted,body)
            VALUES(?,?,?,?,?,?) AS incoming ON DUPLICATE KEY UPDATE
            reply_author_id=IF(incoming.revision>comment_card.revision,incoming.reply_author_id,comment_card.reply_author_id),
            deleted=IF(incoming.revision>comment_card.revision,incoming.deleted,comment_card.deleted),
            body=IF(incoming.revision>comment_card.revision,incoming.body,comment_card.body),
            revision=GREATEST(comment_card.revision,incoming.revision)
            """),c.id(),c.propertyId(),c.version(),c.replyTo(),c.deleted(),c.deleted()?null:c.body());
    }
    void follow(Display.Follow f) {
        db.update((db.postgres() ? """
            INSERT INTO follow_state(follower_user_id,followed_user_id,active,revision) VALUES(?,?,?,?)
            ON CONFLICT(follower_user_id,followed_user_id) DO UPDATE SET active=EXCLUDED.active, revision=EXCLUDED.revision WHERE EXCLUDED.revision>follow_state.revision
            """ : """
            INSERT INTO follow_state(follower_user_id,followed_user_id,active,revision) VALUES(?,?,?,?) AS incoming
            ON DUPLICATE KEY UPDATE active=IF(incoming.revision>follow_state.revision,incoming.active,follow_state.active),
            revision=GREATEST(follow_state.revision,incoming.revision)
            """),f.from(),f.to(),f.active(),f.version());
    }
    private void deliver(DomainOutbox.Fact fact,SocialActivity event) {
        for(long recipient:event.recipients().stream().sorted().toList()){
            String table=shards.table(UserShards.Table.social_notification,recipient);
            // 首批旧键已按原号迁入，重投时仍使用旧键，其余采用有来源的唯一号。
            String key=db.count("SELECT COUNT(*) FROM notification_identity WHERE recipient_user_id=? AND source_event_id=?",
                    recipient,fact.key())>0 ? fact.key() : "promotion:"+fact.key();
            db.update((db.postgres() ? """
                INSERT INTO notification_identity(recipient_user_id,source_event_id) VALUES(?,?)
                ON CONFLICT(recipient_user_id,source_event_id) DO NOTHING
                """ : """
                INSERT INTO notification_identity(recipient_user_id,source_event_id) VALUES(?,?)
                ON DUPLICATE KEY UPDATE id=id
                """),recipient,key);
            long id=db.count("SELECT id FROM notification_identity WHERE recipient_user_id=? AND source_event_id=?",recipient,key);
            db.update("INSERT INTO "+table+(db.postgres() ? """
                (id,recipient_user_id,actor_user_id,kind,property_id,comment_id,source_event_id,created_at)
                VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(recipient_user_id,source_event_id) DO NOTHING
                """ : """
                (id,recipient_user_id,actor_user_id,kind,property_id,comment_id,source_event_id,created_at)
                VALUES(?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE id=id
                """),id,recipient,event.actorId(),event.action().name(),event.propertyId(),event.commentId(),
                key,Timestamp.from(fact.occurredAt()));
        }
    }
}
