package com.enjoyrent.support;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.catalog.dto.CatalogContracts.View;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.support.notice.BusinessNoticeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 用户个人收藏与未读业务服务。所有查询限定当前账号，通知已读与会话参与关系在服务端核验。 */
@Service @RequiredArgsConstructor @Transactional(isolation=Isolation.READ_COMMITTED)
public class UserHubService {
    private final BusinessStore db;
    private final PropertyService properties;
    /** 当前账号的未读通知数与未读会话数，消息按会话去重。 */
    public record Unread(long notifications,long messages) { }
    /** 分页读取本人仍公开的房源收藏，列表与总数使用相同公开条件。 */
    @Transactional(readOnly=true)
    public PageResult<View> favorites(BusinessActor actor,int page,int size){
        PageResult.validate(page,size);
        String from=" FROM property_post_favorite f JOIN rental_property r ON r.id=f.property_id WHERE f.user_id=? AND r.status='APPROVED' AND r.published=TRUE";
        return new PageResult<>(db.list("SELECT r.id"+from+" ORDER BY f.created_at DESC,r.id DESC LIMIT ? OFFSET ?",actor.userId(),size,(page-1)*size)
                .stream().map(row->properties.publicDetail(row.number("id"))).toList(),page,size,db.count("SELECT COUNT(*)"+from,actor.userId()));
    }
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    @Transactional(readOnly=true)
    public Unread unread(BusinessActor actor) { return unread(actor,ChatScope.PERSONAL); }

    @Transactional(readOnly=true)
    public Unread unread(BusinessActor actor,ChatScope scope) {
        scope.authorize(actor);
        long me=actor.userId();
        return new Unread(db.count("SELECT COUNT(*) FROM social_notification WHERE recipient_user_id=? AND read_at IS NULL",me)
                +BusinessNoticeService.countUnread(db,me),
                db.count("SELECT COUNT(DISTINCT c.id) FROM notification n JOIN conversation c ON c.id=n.subject_id "+
                        "WHERE n.user_id=? AND n.subject_type='CONVERSATION' AND n.read_at IS NULL AND "+ChatAccess.MEMBER,
                        me,me,scope.name(),me,scope.name()));
    }
    public void readConversation(long id,BusinessActor actor) { readConversation(id,actor,ChatScope.PERSONAL); }

    public void readConversation(long id,BusinessActor actor,ChatScope scope) {
        long target=ChatAccess.member(db,id,actor,scope,true).number("id");
        int read=db.update("UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE user_id=? AND subject_type='CONVERSATION' AND subject_id=? AND read_at IS NULL",
                actor.userId(),target);
        if(read>0) events.publishEvent(com.enjoyrent.support.event.ConversationChanged.read(target,actor.userId(),scope));
    }
}
