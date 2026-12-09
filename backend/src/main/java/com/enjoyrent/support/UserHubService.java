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
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.enjoyrent.support.event.ChatEvents chatEvents;

    @Transactional(readOnly=true)
    public Unread unread(BusinessActor actor) { return unread(actor,ChatScope.PERSONAL); }

    @Transactional(readOnly=true)
    public Unread unread(BusinessActor actor,ChatScope scope) {
        return unread(actor,scope,scope==ChatScope.OWNER?"OWNER":"TENANT");
    }
    @Transactional(readOnly=true)
    public Unread unread(BusinessActor actor,ChatScope scope,String audience) {
        scope.authorize(actor);
        long me=actor.userId();
        boolean workbench=chatEvents!=null && !"TENANT".equals(audience);
        if (workbench) actor.require(audience);
        long notices=workbench ? db.count("""
                SELECT COUNT(*) FROM business_notice_entry WHERE user_id=? AND audience=? AND read_at IS NULL
                """,me,audience)
                : db.count("SELECT COUNT(*) FROM social_notification WHERE recipient_user_id=? AND read_at IS NULL",me)
                    +BusinessNoticeService.countUnread(db,me,chatEvents!=null);
        return new Unread(notices,
                db.count("SELECT COUNT(*) FROM conversation c CROSS JOIN (SELECT ? me) viewer WHERE ("+
                        ChatAccess.unread(chatEvents!=null)+") AND "+ChatAccess.MEMBER,
                        me,me,scope.name(),me,scope.name()));
    }
    public void readConversation(long id,BusinessActor actor) { readConversation(id,actor,ChatScope.PERSONAL); }

    public void readConversation(long id,BusinessActor actor,ChatScope scope) {
        readConversation(id,actor,scope,null);
    }
    public void readConversation(long id,BusinessActor actor,ChatScope scope,Long throughMessageId) {
        long target=ChatAccess.member(db,id,actor,scope,true).number("id");
        if (throughMessageId!=null && db.count("SELECT COUNT(*) FROM consultation_message WHERE conversation_id=? AND id=?",target,throughMessageId)!=1)
            throw missing();
        long through=throughMessageId==null ? Long.MAX_VALUE : throughMessageId;
        boolean advanced=chatEvents!=null && chatEvents.advanceRead(target,actor.userId(),through);
        String update="UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE user_id=? AND subject_type='CONVERSATION' AND subject_id=? AND read_at IS NULL";
        int read=chatEvents==null ? db.update(update,actor.userId(),target)
                : db.update(update+" AND (source_message_id IS NULL OR source_message_id<=?)",actor.userId(),target,through);
        if(read>0 || advanced) events.publishEvent(com.enjoyrent.support.event.ConversationChanged.read(target,actor.userId(),scope));
    }
}
