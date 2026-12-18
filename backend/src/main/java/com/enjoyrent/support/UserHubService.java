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
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<View> favorites(BusinessActor actor,int page,int size){
        return properties.favorites(actor,page,size);
    }
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationEventPublisher events;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.enjoyrent.support.event.ChatEvents chatEvents;

    /** 默认统计本人在个人身份下的未读通知数和未读会话数。 */
    @Transactional(readOnly=true)
    public Unread unread(BusinessActor actor) { return unread(actor,ChatScope.PERSONAL); }

    /** 根据会话身份选择房东或租客通知范围，查询相应的未读数。 */
    @Transactional(readOnly=true)
    public Unread unread(BusinessActor actor,ChatScope scope) {
        return unread(actor,scope,scope==ChatScope.OWNER?"OWNER":"TENANT");
    }
    /** 分别统计指定范围内的未读通知和当前身份参与的未读会话。启用分布式聊天后，工作台通知按接收角色单独计数。 */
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
    /** 以个人身份将当前会话标记为已读。 */
    public void readConversation(long id,BusinessActor actor) { readConversation(id,actor,ChatScope.PERSONAL); }

    /** 以指定身份将当前会话标记为已读，不指定截止消息。 */
    public void readConversation(long id,BusinessActor actor,ChatScope scope) {
        readConversation(id,actor,scope,null);
    }
    /** 锁定会话并校验截止消息归属。启用分布式聊天后按截止编号推进已读位置，只有已读位置或通知状态发生变化才发布事件。 */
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
