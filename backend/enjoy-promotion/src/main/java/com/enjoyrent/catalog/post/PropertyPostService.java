package com.enjoyrent.catalog.post;

import com.enjoyrent.catalog.cache.PropertyCacheKeys;
import com.enjoyrent.catalog.cache.PropertyStats;
import com.enjoyrent.catalog.cache.PropertyStatsStore;
import com.enjoyrent.catalog.post.PropertyPostContracts.*;
import com.enjoyrent.transport.InternalClient;
import com.enjoyrent.transport.Display;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.cache.BusinessCache;
import com.enjoyrent.support.social.SocialService;
import com.enjoyrent.support.social.SocialActivity;
import com.enjoyrent.support.social.SocialActivity.Action;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 房源帖子的公开资料与互动服务。写入锁定房源并核实公开状态，点赞收藏幂等，评论按账号与请求标识去重。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class PropertyPostService {
    private final BusinessStore db;
    private final SocialService notifications;
    private final InternalClient client;
    private final DomainOutbox outbox;
    private final PropertyStatsStore stats;
    private final BusinessCache cache;
    private static final String AUTHOR_JOIN = " JOIN author_card u ON u.id=c.author_user_id LEFT JOIN property_comment_reply cr ON cr.comment_id=c.id"
        +" LEFT JOIN property_post_comment target ON target.id=cr.reply_to_comment_id AND target.deleted=FALSE LEFT JOIN author_card tu ON tu.id=target.author_user_id ";
    private static final String COMMENT_COLUMNS = "c.*,u.username,cr.reply_to_comment_id,COALESCE(u.display_name,u.username) display_name,COALESCE(u.bio,'') bio,tu.username reply_to_username,"
        +"(SELECT COUNT(*) FROM property_comment_like l WHERE l.comment_id=c.id) like_count,EXISTS(SELECT 1 FROM property_comment_like l WHERE l.comment_id=c.id AND l.user_id=?) liked";

    /** 匿名可读公开房东资料与互动总数；只有当前访问者能读取自己的关系状态。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Social social(long propertyId, Long viewerId) {
        long ownerId = requirePublic(propertyId,false);
        var counts = PropertyStats.class.cast(cache.get(PropertyCacheKeys.stats(propertyId)));
        if (counts == null) throw missing();
        return socialResponse(propertyId, ownerId, viewerId, counts);
    }

    /** 热读仍向主库读取当前房东的公开资料；只有登录时才查询访问者的两条关系。 */
    private Social socialResponse(long propertyId, long ownerId, Long viewerId, PropertyStats counts) {
        String author = "SELECT u.username, COALESCE(u.display_name,u.username) display_name, COALESCE(u.bio,'') bio";
        String from = " FROM author_card u WHERE u.id=?";
        Row row = viewerId == null ? db.one(author + from, ownerId) : db.one(author + """
                , EXISTS(SELECT 1 FROM property_post_like WHERE property_id=? AND user_id=?) liked,
                  EXISTS(SELECT 1 FROM property_post_favorite WHERE property_id=? AND user_id=?) favorited
                """ + from, propertyId, viewerId, propertyId, viewerId, ownerId);
        if (row == null) throw missing();
        return new Social(new Author(ownerId, row.text("display_name"), row.text("bio"), row.text("username")),
                counts.likes(), counts.favorites(), counts.comments(),
                viewerId != null && row.number("liked") != 0, viewerId != null && row.number("favorited") != 0);
    }

    /** 分页读取公开房源的未删除评论，按发布顺序展示并限制每次读取规模。 */
    @Transactional(readOnly=true)
    public PageResult<Comment> comments(long propertyId, int page, int size) {
        return comments(propertyId,page,size,null);
    }

    /** 分页读取房源评论，当前账号点赞状态只取安全链验证的访问者。 */
    @Transactional(readOnly=true)
    public PageResult<Comment> comments(long propertyId,int page,int size,Long viewer) {
        PageResult.validate(page, size);
        requirePublic(propertyId, false);
        String filter = " WHERE c.property_id=? AND c.deleted=FALSE";
        return new PageResult<>(db.list("SELECT " + COMMENT_COLUMNS + " FROM property_post_comment c" + AUTHOR_JOIN
                + filter + " ORDER BY c.id ASC LIMIT ? OFFSET ?", viewer==null?-1L:viewer,propertyId, size, (page - 1) * size)
                .stream().map(this::comment).toList(), page, size,
                db.count("SELECT COUNT(*) FROM property_post_comment WHERE property_id=? AND deleted=FALSE", propertyId));
    }

    /** 设置而非反转点赞或收藏关系，重复请求不会重复计数；表名仅从服务端两个固定值选取。 */
    public Social react(long propertyId, boolean favorite, boolean enabled, BusinessActor actor) {
        long ownerId = requirePublic(propertyId, true);
        String table = favorite ? "property_post_favorite" : "property_post_like";
        boolean changed;
        if (enabled) {
            changed = db.count("SELECT COUNT(*) FROM " + table + " WHERE property_id=? AND user_id=?", propertyId, actor.userId()) == 0;
            if (changed) db.update("INSERT INTO " + table + "(property_id,user_id) VALUES(?,?)", propertyId, actor.userId());
        } else {
            changed = db.update("DELETE FROM " + table + " WHERE property_id=? AND user_id=?", propertyId, actor.userId()) != 0;
        }
        if (changed) {
            statsChanged(new SocialActivity(favorite ? Action.FAVORITE : Action.LIKE, enabled,
                    actor.userId(), ownerId, propertyId, null, null));
        }
        return socialResponse(propertyId, ownerId, actor.userId(), stats.counts(propertyId).value());
    }

    private void statsChanged(SocialActivity activity) {
        long version = stats.advance(activity.propertyId());
        notifications.record(activity,version);
        cache.invalidateAfterCommit(PropertyCacheKeys.stats(activity.propertyId()),version);
    }

    /** 在房源锁内保存纯文本评论，同一UUID修改正文会冲突，删除后的请求不能复活评论。 */
    public Comment addComment(long propertyId, WriteComment input, BusinessActor actor) {
        long ownerId = requirePublic(propertyId, true);
        if (input.body() == null || input.body().isBlank() || input.body().length() > 1000 || input.requestId() == null) {
            throw bad("评论须为1至1000字的非空文字");
        }
        String body = input.body().trim();
        Row prior = db.one("SELECT * FROM property_post_comment WHERE property_id=? AND author_user_id=? AND request_id=?",
                propertyId, actor.userId(), input.requestId().toString());
        if (prior != null) {
            Row reply = db.one("SELECT reply_to_comment_id FROM property_comment_reply WHERE comment_id=?", prior.number("id"));
            Long priorTarget = reply == null ? null : reply.nullable("reply_to_comment_id");
            if (prior.number("deleted") != 0 || !prior.text("body").equals(body)
                    || !java.util.Objects.equals(priorTarget, input.replyToCommentId())) throw conflict("评论请求已使用，请刷新后重新发布");
            return readComment(prior.number("id"));
        }
        Long replyAuthor = null;
        if (input.replyToCommentId() != null) {
            Row parent = db.one("SELECT author_user_id FROM property_post_comment WHERE id=? AND property_id=? AND deleted=FALSE",
                    input.replyToCommentId(), propertyId);
            if (parent == null) throw missing();
            replyAuthor = parent.number("author_user_id");
        }
        long id = db.insert("INSERT INTO property_post_comment(property_id,author_user_id,body,request_id) VALUES(?,?,?,?)",
                propertyId, actor.userId(), body, input.requestId().toString());
        if (input.replyToCommentId() != null) db.update("INSERT INTO property_comment_reply(comment_id,reply_to_comment_id) VALUES(?,?)", id, input.replyToCommentId());
        long version=outbox.next("COMMENT",id);
        outbox.change("CommentChanged","COMMENT",id,version,new Display.Comment(id,propertyId,version,replyAuthor,false,body));
        statsChanged(new SocialActivity(Action.COMMENT, true, actor.userId(), ownerId, propertyId, id, replyAuthor));
        return readComment(id);
    }

    /** 评论作者或管理员可以删除评论，保留请求标识以避免网络重试重新创建已删除内容。 */
    public void deleteComment(long propertyId, long commentId, BusinessActor actor) {
        long ownerId = requirePublic(propertyId, true);
        Row row = db.one("SELECT * FROM property_post_comment WHERE id=? AND property_id=?", commentId, propertyId);
        if (row == null) throw missing();
        if (row.number("author_user_id") != actor.userId() && !actor.roles().contains("ROLE_ADMIN")) throw forbidden();
        if (db.update("UPDATE property_post_comment SET deleted=TRUE WHERE id=? AND property_id=? AND deleted=FALSE",
                commentId, propertyId) == 1) {
            var reply=db.one("""
                SELECT p.author_user_id FROM property_comment_reply s JOIN property_post_comment p ON p.id=s.reply_to_comment_id
                WHERE s.comment_id=?
                """,commentId);
            long version=outbox.next("COMMENT",commentId);
            outbox.change("CommentChanged","COMMENT",commentId,version,new Display.Comment(commentId,propertyId,version,
                    reply==null?null:reply.number("author_user_id"),true,null));
            statsChanged(new SocialActivity(Action.COMMENT, false, actor.userId(), ownerId, propertyId, commentId, null));
        }
    }

    /** 权威可见性验证在本地加锁前完成，互动在本地按房源号串行。过期展示由读取时复核拦截。 */
    private long requirePublic(long propertyId, boolean lock) {
        long owner=client.call("property","/internal/homes/host",propertyId,Long.class);
        if(lock) {
            int inserted=db.update((db.postgres() ? """
                INSERT INTO fact_version(object_kind,object_key,revision) VALUES('INTERACTION',?,0)
                ON CONFLICT(object_kind,object_key) DO NOTHING
                """ : """
                INSERT INTO fact_version(object_kind,object_key,revision) VALUES('INTERACTION',?,0)
                ON DUPLICATE KEY UPDATE revision=revision
                """),String.valueOf(propertyId));
            if(db.postgres() && inserted==0 && db.one("""
                    SELECT revision FROM fact_version WHERE object_kind='INTERACTION' AND object_key=? FOR UPDATE
                    """,String.valueOf(propertyId))==null)throw new IllegalStateException("互动并发控制记录丢失");
        }
        return owner;
    }

    /** 将刚保存或重试的评论与作者公开展示资料共同读取。 */
    private Comment readComment(long id) {
        return comment(db.one("SELECT " + COMMENT_COLUMNS + " FROM property_post_comment c" + AUTHOR_JOIN + " WHERE c.id=?", -1L,id));
    }

    /** 设置评论点赞关系，检查同一公开房源及未删除状态，重复请求不累加计数。 */
    public Comment likeComment(long propertyId,long commentId,boolean enabled,BusinessActor actor){
        requirePublic(propertyId,true);
        if(db.one("SELECT id FROM property_post_comment WHERE id=? AND property_id=? AND deleted=FALSE",commentId,propertyId)==null)throw missing();
        if(enabled)db.update((db.postgres()
                ? "INSERT INTO property_comment_like(comment_id,user_id) VALUES(?,?) ON CONFLICT(comment_id,user_id) DO NOTHING"
                : "INSERT INTO property_comment_like(comment_id,user_id) VALUES(?,?) ON DUPLICATE KEY UPDATE user_id=user_id"),commentId,actor.userId());
        else db.update("DELETE FROM property_comment_like WHERE comment_id=? AND user_id=?",commentId,actor.userId());
        return comment(db.one("SELECT "+COMMENT_COLUMNS+" FROM property_post_comment c"+AUTHOR_JOIN+" WHERE c.id=?",actor.userId(),commentId));
    }

    /** 将内部评论数据转换为不含请求标识和私有账号字段的公开响应。 */
    private Comment comment(Row row) {
        return new Comment(row.number("id"), new Author(row.number("author_user_id"), row.text("display_name"), row.text("bio"),row.text("username")),
                row.text("body"), row.time("created_at"), row.nullable("reply_to_comment_id"),row.text("reply_to_username"),row.number("like_count"),row.number("liked")!=0);
    }
}
