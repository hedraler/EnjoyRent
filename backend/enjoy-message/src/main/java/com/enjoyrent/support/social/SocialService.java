package com.enjoyrent.support.social;

import com.enjoyrent.catalog.post.PropertyPostContracts.Author;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.shard.UserShards;
import com.enjoyrent.support.social.SocialContracts.*;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import static com.enjoyrent.common.business.BusinessRules.*;

@Service
@RequiredArgsConstructor
public class SocialService {
    private final BusinessStore db;
    private final UserShards shards;
    private final InternalClient client;
    private final TransactionTemplate tx;
    private record Slice(List<Row> rows,long total) {}

    public PageResult<Activity> activities(String category,BusinessActor actor,int page,int size) {
        PageResult.validate(page,size);
        String kinds=switch(category){
            case "comments" -> "'COMMENT'";
            case "reactions" -> "'LIKE','FAVORITE'";
            case "follows" -> "'FOLLOW'";
            default -> throw bad("通知类别不合法");
        };
        long me=actor.userId();
        var slice=tx.execute(status->{
            String table=shards.table(UserShards.Table.social_notification,me);
            String where=" WHERE n.recipient_user_id=? AND n.kind IN ("+kinds+")";
            var rows=db.list("""
                SELECT n.*,COALESCE(p.display_name,'用户') display_name,COALESCE(p.bio,'') bio,
                    h.title,h.photo_id,h.visible,h.revision home_version,c.body,c.deleted,c.reply_author_id,c.revision comment_version,
                    COALESCE(a.active,FALSE) following,COALESCE(b.active,FALSE) follows_me
                FROM %s n LEFT JOIN member_card p ON p.id=n.actor_user_id
                LEFT JOIN home_card h ON h.property_id=n.property_id
                LEFT JOIN comment_card c ON c.comment_id=n.comment_id AND c.property_id=n.property_id
                LEFT JOIN follow_state a ON a.follower_user_id=n.recipient_user_id AND a.followed_user_id=n.actor_user_id
                LEFT JOIN follow_state b ON b.follower_user_id=n.actor_user_id AND b.followed_user_id=n.recipient_user_id
                """.formatted(table)+where+" ORDER BY n.created_at DESC,n.id DESC LIMIT ? OFFSET ?",
                me,size,(page-1)*size);
            return new Slice(rows,db.count("SELECT COUNT(*) FROM "+table+" n"+where,me));
        });
        var homes=visible(slice.rows(),"property_id","property","/internal/homes/visibility");
        var comments=visible(slice.rows(),"comment_id","promotion","/internal/comments/visibility");
        var items=slice.rows().stream().map(r->activity(r,homes,comments)).toList();
        return new PageResult<>(items,page,size,slice.total());
    }

    private Map<Long,Long> visible(List<Row> rows,String column,String target,String path) {
        var ids=rows.stream().map(r->r.nullable(column)).filter(Objects::nonNull).distinct().toList();
        if(ids.isEmpty())return Map.of();
        try {
            var result=new HashMap<Long,Long>();
            for(long[] pair: client.call(target,path,new Display.Keys(ids),long[][].class))
                if(pair.length==2)result.put(pair[0],pair[1]);
            return result;
        } catch(RuntimeException unavailable) {
            return Map.of();
        }
    }
    private Activity activity(Row row,Map<Long,Long> homes,Map<Long,Long> comments) {
        Long id=row.nullable("property_id"),comment=row.nullable("comment_id");
        boolean visible=id!=null && Long.valueOf(1).equals(row.nullable("visible"))
                && Objects.equals(homes.get(id),row.number("home_version"));
        boolean deleted=comment!=null && (!Long.valueOf(0).equals(row.nullable("deleted"))
                || !Objects.equals(comments.get(comment),row.number("comment_version")));
        return new Activity(row.number("id"),row.text("kind"),
                new Author(row.number("actor_user_id"),row.text("display_name"),row.text("bio")),
                row.time("created_at"),row.time("read_at"),id,
                visible?row.text("title"):null,visible?row.nullable("photo_id"):null,visible,comment,
                visible && !deleted?row.text("body"):null,deleted,
                Objects.equals(row.nullable("reply_author_id"),row.nullable("recipient_user_id")),
                new FollowState(row.number("following")!=0,row.number("follows_me")!=0));
    }

    @Transactional
    public void read(long id,BusinessActor actor) {
        String table=shards.table(UserShards.Table.social_notification,actor.userId());
        if (db.one("SELECT id FROM "+table+" WHERE id=? AND recipient_user_id=?",id,actor.userId())==null)
            throw missing();
        db.update("UPDATE "+table+" SET read_at=COALESCE(read_at,CURRENT_TIMESTAMP(3)) WHERE id=? AND recipient_user_id=?",id,actor.userId());
    }
}
