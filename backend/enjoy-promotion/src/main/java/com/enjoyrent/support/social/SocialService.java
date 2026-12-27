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
    private final com.enjoyrent.infrastructure.messaging.DomainOutbox outbox;
    /** 读取两个方向的当前关注关系，目标须为真实且启用的账号。 */
    @Transactional(readOnly=true)
    public FollowState relationship(long target, BusinessActor actor) {
        if (db.count("SELECT COUNT(*) FROM author_card WHERE id=? AND enabled=TRUE", target) != 1) throw missing();
        Row row = db.one("SELECT EXISTS(SELECT 1 FROM user_follow WHERE follower_user_id=? AND followed_user_id=?) following,"
                + "EXISTS(SELECT 1 FROM user_follow WHERE follower_user_id=? AND followed_user_id=?) follows_me",
                actor.userId(), target, target, actor.userId());
        return new FollowState(row.number("following") != 0, row.number("follows_me") != 0);
    }

    /** 按账号编号顺序加锁，幂等建立或取消关注；只有新建关系才写通知，取消关系不删除历史通知。 */
    public FollowState follow(long target, boolean enabled, BusinessActor actor) {
        if (target == actor.userId()) throw bad("不能关注自己");
        long low = Math.min(target, actor.userId()), high = Math.max(target, actor.userId());
        if (db.one("SELECT id FROM author_card WHERE id=? AND enabled=TRUE FOR UPDATE", low) == null
                || db.one("SELECT id FROM author_card WHERE id=? AND enabled=TRUE FOR UPDATE", high) == null) throw missing();
        boolean exists = db.count("SELECT COUNT(*) FROM user_follow WHERE follower_user_id=? AND followed_user_id=?", actor.userId(), target) > 0;
        if (enabled && !exists) {
            db.update("INSERT INTO user_follow(follower_user_id,followed_user_id) VALUES(?,?)", actor.userId(), target);

        } else if (!enabled && exists) {
            db.update("DELETE FROM user_follow WHERE follower_user_id=? AND followed_user_id=?", actor.userId(), target);
        }
        if(exists!=enabled){
            long rev=outbox.next("FOLLOW",actor.userId()+"_"+target);
            var follow=new com.enjoyrent.transport.Display.Follow(actor.userId(),target,enabled,rev);
            outbox.record("FOLLOW_"+actor.userId()+"_"+target+"_"+rev,"FollowChanged","USER",target,rev,follow,
                    com.enjoyrent.infrastructure.messaging.DomainOutbox.Channel.SOCIAL,null);
        }
        return relationship(target, actor);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public boolean record(SocialActivity activity,Long statsVersion) {
        long id=Objects.requireNonNull(activity.propertyId());
        outbox.record("PROPERTY_INTERACTION_"+id+"_"+statsVersion,"PropertyInteraction","PROPERTY",id,
                statsVersion,activity,com.enjoyrent.infrastructure.messaging.DomainOutbox.Channel.SOCIAL,null);
        return true;
    }
}
