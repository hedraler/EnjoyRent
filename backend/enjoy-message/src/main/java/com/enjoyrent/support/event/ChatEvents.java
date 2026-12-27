package com.enjoyrent.support.event;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import com.enjoyrent.support.ChatAccess;
import com.enjoyrent.support.ChatScope;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name="app.phase4.enabled", havingValue="true")
public class ChatEvents implements com.enjoyrent.infrastructure.messaging.FactHandler {
    public static final String STORED="MessageStored", CREATED="ConversationCreated", READ="ConversationRead";
    public static final String OWNER_HINT="OwnerChatHintStored";
    public record Reference(long conversationId,long messageId,long readerId) {}
    private final DomainOutbox outbox;
    private final BusinessStore db;

    @EventListener
    @Transactional(propagation=Propagation.MANDATORY)
    public void record(ConversationChanged change) {
        long id=change.conversationId();
        String type, key;
        long message=0, reader=0;
        switch (change.type()) {
            case "NEW_MESSAGE" -> {
                type=STORED; message=change.message().id(); key="chat:message:"+message;
                db.update("UPDATE consultation_message SET async_notice=TRUE WHERE id=? AND conversation_id=?",message,id);
            }
            case "CONVERSATION_CREATED" -> { type=CREATED; key="chat:created:"+id; }
            case "CONVERSATION_READ" -> { type=READ; reader=change.firstUserId(); key="chat:read:"+UUID.randomUUID(); }
            default -> throw new IllegalArgumentException("未知会话事件");
        }
        outbox.record(key,type,"CONVERSATION",id,null,new Reference(id,message,reader),DomainOutbox.Channel.CONVERSATION,null);
    }

    // Both send paths lock the conversation before assigning message IDs. Mark-read takes the same lock.
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean advanceRead(long conversation,long reader,long through) {
        long latest=db.count("SELECT COALESCE(MAX(id),0) FROM consultation_message WHERE conversation_id=? AND sender_user_id<>? AND id<=?",conversation,reader,through);
        long previous=db.count("SELECT COALESCE(MAX(message_id),0) FROM chat_read_cursor WHERE conversation_id=? AND user_id=?",conversation,reader);
        if (latest<=previous) return false;
        db.update((db.postgres() ? """
                INSERT INTO chat_read_cursor(conversation_id,user_id,message_id,read_at) VALUES(?,?,?,CURRENT_TIMESTAMP(3))
                ON CONFLICT(conversation_id,user_id) DO UPDATE SET message_id=EXCLUDED.message_id,read_at=EXCLUDED.read_at WHERE EXCLUDED.message_id>chat_read_cursor.message_id
                """ : """
                INSERT INTO chat_read_cursor(conversation_id,user_id,message_id,read_at) VALUES(?,?,?,CURRENT_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE message_id=VALUES(message_id),read_at=VALUES(read_at)
                """),conversation,reader,latest);
        return true;
    }

    @Override
    public boolean accepts(String source,String type){return source.equals("message") && type.equals(STORED);}

    @Override
    public void apply(DomainOutbox.Fact fact){ receive(fact); }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public boolean receive(DomainOutbox.Fact fact) {
        long conversation=fact.id(), message=fact.payload().path("messageId").asLong();
        var c=db.one("SELECT * FROM conversation WHERE id=? AND legacy_only=FALSE FOR UPDATE",conversation);
        var m=db.one("SELECT sender_user_id,created_at FROM consultation_message WHERE id=? AND conversation_id=?",message,conversation);
        if (c==null || m==null) throw new IllegalStateException("私信事件引用不存在");
        long sender=m.number("sender_user_id");
        if (sender!=c.number("user_low") && sender!=c.number("user_high")) throw new IllegalStateException("私信发送人不属于该会话");
        long peer=ChatAccess.other(c,sender);
        if (db.count("SELECT COUNT(*) FROM notification WHERE user_id=? AND subject_type='CONVERSATION' AND source_message_id=?",peer,message)>0)
            return true;
        db.update((db.postgres() ? """
                INSERT INTO notification(user_id,title,subject_type,subject_id,source_message_id,created_at,read_at)
                VALUES(?,'收到新的私信消息','CONVERSATION',?,?,?,
                   (SELECT read_at FROM chat_read_cursor WHERE conversation_id=? AND user_id=? AND message_id>=?))
                ON CONFLICT(user_id,subject_type,source_message_id) DO NOTHING
                """ : """
                INSERT INTO notification(user_id,title,subject_type,subject_id,source_message_id,created_at,read_at)
                VALUES(?,'收到新的私信消息','CONVERSATION',?,?,?,
                   (SELECT read_at FROM chat_read_cursor WHERE conversation_id=? AND user_id=? AND message_id>=?))
                ON DUPLICATE KEY UPDATE id=id
                """),peer,conversation,message,m.time("created_at"),conversation,peer,message);
        if (ChatAccess.scopeOf(c,peer)==ChatScope.OWNER) {
            db.update((db.postgres() ? """
                    INSERT INTO notification(user_id,title,subject_type,subject_id,source_message_id,created_at)
                    VALUES(?,'房东工作台收到一条私信','OWNER_CHAT_HINT',0,?,?) ON CONFLICT(user_id,subject_type,source_message_id) DO NOTHING
                    """ : """
                    INSERT INTO notification(user_id,title,subject_type,subject_id,source_message_id,created_at)
                    VALUES(?,'房东工作台收到一条私信','OWNER_CHAT_HINT',0,?,?) ON DUPLICATE KEY UPDATE id=id
                    """),peer,message,m.time("created_at"));
            db.update((db.postgres() ? """
                    INSERT INTO business_notice_entry(notice_id,user_id,audience,action,created_at,title,subject_type,subject_id)
                    SELECT id,user_id,'OWNER_HINT','RECEIVE',created_at,title,subject_type,subject_id FROM notification
                    WHERE user_id=? AND subject_type='OWNER_CHAT_HINT' AND source_message_id=?
                    ON CONFLICT(notice_id) DO NOTHING
                    """ : """
                    INSERT INTO business_notice_entry(notice_id,user_id,audience,action,created_at,title,subject_type,subject_id)
                    SELECT id,user_id,'OWNER_HINT','RECEIVE',created_at,title,subject_type,subject_id FROM notification
                    WHERE user_id=? AND subject_type='OWNER_CHAT_HINT' AND source_message_id=?
                    ON DUPLICATE KEY UPDATE notice_id=notice_id
                    """),peer,message);
            outbox.record("chat:hint:"+message,OWNER_HINT,"CONVERSATION",conversation,null,
                    new Reference(conversation,message,peer),DomainOutbox.Channel.CONVERSATION,null);
        }
        return true;
    }
}
