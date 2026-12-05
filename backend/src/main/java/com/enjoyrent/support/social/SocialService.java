package com.enjoyrent.support.social;

import com.enjoyrent.catalog.post.PropertyPostContracts.Author;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.social.SocialContracts.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 读取收件箱时复核当前内容与双向关注关系。按动作选择同步通知或事务 Outbox。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class SocialService {
    private final BusinessStore db;
    @Autowired(required=false) private SocialEvents events;

    /** 私有收件箱按互动类别分页，查询当前公开的房源首图及双方关注关系，不读取详细地址或产权材料。 */
    @Transactional(readOnly=true)
    public PageResult<Activity> activities(String category, BusinessActor actor, int page, int size) {
        PageResult.validate(page, size);
        String kinds = switch (category) {
            case "comments" -> "'COMMENT'";
            case "reactions" -> "'LIKE','FAVORITE'";
            case "follows" -> "'FOLLOW'";
            default -> throw bad("通知类别不合法");
        };
        String filter = " WHERE n.recipient_user_id=? AND n.kind IN (" + kinds + ")";
        String columns = "n.*,COALESCE(p.display_name,u.username) display_name,COALESCE(p.bio,'') bio,"
                + "(r.status='APPROVED' AND r.published=TRUE) available,"
                + "JSON_UNQUOTE(JSON_EXTRACT(v.snapshot_json,'$.input.title')) property_title,"
                + "JSON_UNQUOTE(JSON_EXTRACT(v.snapshot_json,'$.input.photoFileIds[0]')) photo_id,"
                + "c.body,c.deleted,original.author_user_id reply_author,"
                + "EXISTS(SELECT 1 FROM user_follow f WHERE f.follower_user_id=n.recipient_user_id AND f.followed_user_id=n.actor_user_id) following,"
                + "EXISTS(SELECT 1 FROM user_follow f WHERE f.follower_user_id=n.actor_user_id AND f.followed_user_id=n.recipient_user_id) follows_me";
        String from = " FROM social_notification n JOIN app_user u ON u.id=n.actor_user_id"
                + " LEFT JOIN user_profile p ON p.user_id=u.id LEFT JOIN rental_property r ON r.id=n.property_id"
                + " LEFT JOIN property_revision v ON v.property_id=r.id AND v.revision_number=r.revision_number AND r.status='APPROVED' AND r.published=TRUE"
                + " LEFT JOIN property_post_comment c ON c.id=n.comment_id"
                + " LEFT JOIN property_comment_reply cr ON cr.comment_id=c.id"
                + " LEFT JOIN property_post_comment original ON original.id=cr.reply_to_comment_id";
        return new PageResult<>(db.list("SELECT " + columns + from + filter + " ORDER BY n.created_at DESC,n.id DESC LIMIT ? OFFSET ?",
                actor.userId(), size, (page - 1) * size).stream().map(this::activity).toList(), page, size,
                db.count("SELECT COUNT(*) FROM social_notification n" + filter, actor.userId()));
    }

    /** 读取两个方向的当前关注关系，目标须为真实且启用的账号。 */
    @Transactional(readOnly=true)
    public FollowState relationship(long target, BusinessActor actor) {
        if (db.count("SELECT COUNT(*) FROM app_user WHERE id=? AND enabled=TRUE", target) != 1) throw missing();
        Row row = db.one("SELECT EXISTS(SELECT 1 FROM user_follow WHERE follower_user_id=? AND followed_user_id=?) following,"
                + "EXISTS(SELECT 1 FROM user_follow WHERE follower_user_id=? AND followed_user_id=?) follows_me",
                actor.userId(), target, target, actor.userId());
        return new FollowState(row.number("following") != 0, row.number("follows_me") != 0);
    }

    /** 按账号编号顺序加锁，幂等建立或取消关注；只有新建关系才写通知，取消关系不删除历史通知。 */
    public FollowState follow(long target, boolean enabled, BusinessActor actor) {
        if (target == actor.userId()) throw bad("不能关注自己");
        long low = Math.min(target, actor.userId()), high = Math.max(target, actor.userId());
        if (db.one("SELECT id FROM app_user WHERE id=? AND enabled=TRUE FOR UPDATE", low) == null
                || db.one("SELECT id FROM app_user WHERE id=? AND enabled=TRUE FOR UPDATE", high) == null) throw missing();
        boolean exists = db.count("SELECT COUNT(*) FROM user_follow WHERE follower_user_id=? AND followed_user_id=?", actor.userId(), target) > 0;
        if (enabled && !exists) {
            db.update("INSERT INTO user_follow(follower_user_id,followed_user_id) VALUES(?,?)", actor.userId(), target);
            record(new SocialActivity(SocialActivity.Action.FOLLOW, true, actor.userId(), target, null, null, null), null);
        } else if (!enabled && exists) {
            db.update("DELETE FROM user_follow WHERE follower_user_id=? AND followed_user_id=?", actor.userId(), target);
        }
        return relationship(target, actor);
    }

    /** 返回 true 表示此动作已经切至 Outbox，由其独立消费组负责统计失效。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean record(SocialActivity activity, Long statsVersion) {
        if (events != null && events.recordIfEnabled(activity, statsVersion)) return true;
        for (long recipient : activity.recipients()) {
            db.update("INSERT INTO social_notification(recipient_user_id,actor_user_id,kind,property_id,comment_id) VALUES(?,?,?,?,?)",
                    recipient, activity.actorId(), activity.action().name(), activity.propertyId(), activity.commentId());
        }
        return false;
    }

    /** 任一收件人写入失败时整条消息重投。去重更新不覆盖首次写入时间和已读时间。 */
    public void deliver(String eventId, SocialActivity activity) {
        for (long recipient : activity.recipients()) {
            db.update("""
                    INSERT INTO social_notification(recipient_user_id,actor_user_id,kind,property_id,comment_id,source_event_id,created_at)
                    VALUES(?,?,?,?,?,?,(SELECT occurred_at FROM domain_event_outbox WHERE event_id=?))
                    ON DUPLICATE KEY UPDATE id=social_notification.id
                    """, recipient, activity.actorId(), activity.action().name(), activity.propertyId(), activity.commentId(), eventId, eventId);
        }
    }

    /** 幂等标记本人互动通知已读，不能借通知编号修改其他人的记录。 */
    public void read(long id, BusinessActor actor) {
        if (db.one("SELECT id FROM social_notification WHERE id=? AND recipient_user_id=?", id, actor.userId()) == null) throw missing();
        db.update("UPDATE social_notification SET read_at=COALESCE(read_at,UTC_TIMESTAMP(3)) WHERE id=? AND recipient_user_id=?", id, actor.userId());
    }

    /** 构建最小公开通知视图；下架房源不输出标题首图，删除评论不输出旧正文。 */
    private Activity activity(Row row) {
        boolean available = Long.valueOf(1).equals(row.nullable("available"));
        boolean deleted = row.nullable("comment_id") != null && !Long.valueOf(0).equals(row.nullable("deleted"));
        String photo = row.text("photo_id");
        Long photoId = available && photo != null && photo.matches("[1-9][0-9]*") ? Long.valueOf(photo) : null;
        return new Activity(row.number("id"), row.text("kind"),
                new Author(row.number("actor_user_id"), row.text("display_name"), row.text("bio")),
                row.time("created_at"), row.time("read_at"), row.nullable("property_id"),
                available ? row.text("property_title") : null, photoId, available, row.nullable("comment_id"),
                available && !deleted ? row.text("body") : null, deleted,
                Objects.equals(row.nullable("reply_author"), row.nullable("recipient_user_id")),
                new FollowState(row.number("following") != 0, row.number("follows_me") != 0));
    }
}
