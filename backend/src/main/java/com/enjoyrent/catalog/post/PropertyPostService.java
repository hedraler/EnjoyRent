package com.enjoyrent.catalog.post;

import com.enjoyrent.catalog.post.PropertyPostContracts.*;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.social.SocialService;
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
    private static final String AUTHOR_JOIN = " JOIN app_user u ON u.id=c.author_user_id LEFT JOIN user_profile p ON p.user_id=u.id LEFT JOIN property_comment_reply cr ON cr.comment_id=c.id ";
    private static final String COMMENT_COLUMNS = "c.*,cr.reply_to_comment_id,COALESCE(p.display_name,u.username) display_name,COALESCE(p.bio,'') bio";

    /** 匿名可读公开房东资料与互动总数；只有当前访问者能读取自己的关系状态。 */
    @Transactional(readOnly=true)
    public Social social(long propertyId, Long viewerId) {
        Row owner = db.one("SELECT r.owner_user_id,COALESCE(p.display_name,u.username) display_name,COALESCE(p.bio,'') bio"
                + " FROM rental_property r JOIN app_user u ON u.id=r.owner_user_id LEFT JOIN user_profile p ON p.user_id=u.id"
                + " WHERE r.id=? AND r.status='APPROVED' AND r.published=TRUE", propertyId);
        if (owner == null) throw missing();
        return new Social(new Author(owner.number("owner_user_id"), owner.text("display_name"), owner.text("bio")),
                db.count("SELECT COUNT(*) FROM property_post_like WHERE property_id=?", propertyId),
                db.count("SELECT COUNT(*) FROM property_post_favorite WHERE property_id=?", propertyId),
                db.count("SELECT COUNT(*) FROM property_post_comment WHERE property_id=? AND deleted=FALSE", propertyId),
                viewerId != null && db.count("SELECT COUNT(*) FROM property_post_like WHERE property_id=? AND user_id=?", propertyId, viewerId) > 0,
                viewerId != null && db.count("SELECT COUNT(*) FROM property_post_favorite WHERE property_id=? AND user_id=?", propertyId, viewerId) > 0);
    }

    /** 分页读取公开房源的未删除评论，按发布顺序展示并限制每次读取规模。 */
    @Transactional(readOnly=true)
    public PageResult<Comment> comments(long propertyId, int page, int size) {
        PageResult.validate(page, size);
        requirePublic(propertyId, false);
        String filter = " WHERE c.property_id=? AND c.deleted=FALSE";
        return new PageResult<>(db.list("SELECT " + COMMENT_COLUMNS + " FROM property_post_comment c" + AUTHOR_JOIN
                + filter + " ORDER BY c.id ASC LIMIT ? OFFSET ?", propertyId, size, (page - 1) * size)
                .stream().map(this::comment).toList(), page, size,
                db.count("SELECT COUNT(*) FROM property_post_comment WHERE property_id=? AND deleted=FALSE", propertyId));
    }

    /** 设置而非反转点赞或收藏关系，重复请求不会重复计数；表名仅从服务端两个固定值选取。 */
    public Social react(long propertyId, boolean favorite, boolean enabled, BusinessActor actor) {
        requirePublic(propertyId, true);
        String table = favorite ? "property_post_favorite" : "property_post_like";
        if (enabled) {
            if (db.count("SELECT COUNT(*) FROM " + table + " WHERE property_id=? AND user_id=?", propertyId, actor.userId()) == 0) {
                db.update("INSERT INTO " + table + "(property_id,user_id) VALUES(?,?)", propertyId, actor.userId());
                notifications.propertyActivity(propertyId, favorite ? "FAVORITE" : "LIKE", null, null, actor.userId());
            }
        } else {
            db.update("DELETE FROM " + table + " WHERE property_id=? AND user_id=?", propertyId, actor.userId());
        }
        return social(propertyId, actor.userId());
    }

    /** 在房源锁内保存纯文本评论，同一UUID修改正文会冲突，删除后的请求不能复活评论。 */
    public Comment addComment(long propertyId, WriteComment input, BusinessActor actor) {
        requirePublic(propertyId, true);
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
        if (input.replyToCommentId() != null && db.one("SELECT id FROM property_post_comment WHERE id=? AND property_id=? AND deleted=FALSE",
                input.replyToCommentId(), propertyId) == null) throw missing();
        long id = db.insert("INSERT INTO property_post_comment(property_id,author_user_id,body,request_id) VALUES(?,?,?,?)",
                propertyId, actor.userId(), body, input.requestId().toString());
        if (input.replyToCommentId() != null) db.update("INSERT INTO property_comment_reply(comment_id,reply_to_comment_id) VALUES(?,?)", id, input.replyToCommentId());
        notifications.propertyActivity(propertyId, "COMMENT", id, input.replyToCommentId(), actor.userId());
        return readComment(id);
    }

    /** 评论作者或管理员可以删除评论，保留请求标识以避免网络重试重新创建已删除内容。 */
    public void deleteComment(long propertyId, long commentId, BusinessActor actor) {
        requirePublic(propertyId, true);
        Row row = db.one("SELECT * FROM property_post_comment WHERE id=? AND property_id=?", commentId, propertyId);
        if (row == null) throw missing();
        if (row.number("author_user_id") != actor.userId() && !actor.roles().contains("ROLE_ADMIN")) throw forbidden();
        db.update("UPDATE property_post_comment SET deleted=TRUE WHERE id=? AND property_id=?", commentId, propertyId);
    }

    /** 核实房源处于已审核且上架状态；写入时与上下架和内容修改共享房源行锁。 */
    private void requirePublic(long propertyId, boolean lock) {
        Row row = db.one("SELECT id FROM rental_property WHERE id=? AND status='APPROVED' AND published=TRUE"
                + (lock ? " FOR UPDATE" : ""), propertyId);
        if (row == null) throw missing();
    }

    /** 将刚保存或重试的评论与作者公开展示资料共同读取。 */
    private Comment readComment(long id) {
        return comment(db.one("SELECT " + COMMENT_COLUMNS + " FROM property_post_comment c" + AUTHOR_JOIN + " WHERE c.id=?", id));
    }

    /** 将内部评论数据转换为不含请求标识和私有账号字段的公开响应。 */
    private Comment comment(Row row) {
        return new Comment(row.number("id"), new Author(row.number("author_user_id"), row.text("display_name"), row.text("bio")),
                row.text("body"), row.time("created_at"), row.nullable("reply_to_comment_id"));
    }
}
