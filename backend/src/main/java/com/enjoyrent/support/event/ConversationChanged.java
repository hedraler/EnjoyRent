package com.enjoyrent.support.event;

import com.enjoyrent.support.SupportContracts.Message;
import com.enjoyrent.support.ChatScope;

import java.util.UUID;

/**
 * 咨询会话的事务事件，承载新建会话或新消息以及数据库确定的两位参与人。
 * 推送组件在事务提交后使用此事件通知双方，客户端不能指定事件接收人。
 */
public record ConversationChanged(long conversationId, long firstUserId, ChatScope firstScope,
        long secondUserId, ChatScope secondScope, UUID requestId, Message message, String type) {
    public static ConversationChanged read(long conversationId,long readerId,ChatScope scope) {
        return new ConversationChanged(conversationId,readerId,scope,readerId,scope,null,null,"CONVERSATION_READ");
    }
}
