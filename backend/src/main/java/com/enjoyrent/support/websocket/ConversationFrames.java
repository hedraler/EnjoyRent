package com.enjoyrent.support.websocket;

import com.enjoyrent.support.SupportContracts.Message;

import java.util.UUID;

/**
 * 原生WebSocket咨询协议的数据类型，定义客户端指令和服务端事件。
 * 服务端事件放入ApiResponse的data，凭证仅用于首次鉴权且在日志摘要中隐藏。
 */
public final class ConversationFrames {
    /** 协议类型只提供数据载体。 */
    private ConversationFrames() {
    }

    /** 客户端指令，AUTH使用accessToken，SEND_MESSAGE使用会话、UUID和文字内容。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("context")
    public record Command(String type, String accessToken, Long conversationId, UUID requestId, String body, String workspace) {
        public Command(String type,String token,Long id,UUID request,String body) {
            this(type,token,id,request,body,null);
        }
        /** 隐藏凭证和消息正文，避免对象日志暴露私密数据。 */
        @Override
        public String toString() {
            return "Command[type=" + type + ", conversationId=" + conversationId + ", requestId=" + requestId + "]";
        }
    }

    /** 服务端事件，消息确认和新增消息携带同一数据库消息与请求UUID。 */
    public record Event(String type, UUID requestId, Long conversationId, Message message) {
    }
}
