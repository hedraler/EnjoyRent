package com.enjoyrent.support.event;

import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import com.enjoyrent.support.SupportService;
import com.enjoyrent.support.websocket.ConversationWebSocketHandler;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name="app.phase4.enabled",havingValue="true")
public class ChatDistribution implements MessageListener, SubscriptionListener {
    private record Signal(String type,long conversationId,long messageId,long readerId) {}
    private final SupportService support;
    private final ConversationWebSocketHandler sockets;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    @Value("${app.phase4.redis-channel}") private String channel;

    @Bean
    @ConditionalOnProperty(name="app.phase4.chat-push-enabled",havingValue="true",matchIfMissing=true)
    public RocketSubscription chatPushSubscription(DomainOutbox outbox,
            @Value("${app.phase4.chat-push-group:enjoy-rent-chat-push-v1}") String group) {
        return outbox.subscription(DomainOutbox.Channel.CONVERSATION,
                String.join(" || ",ChatEvents.STORED,ChatEvents.CREATED,ChatEvents.READ,ChatEvents.OWNER_HINT),group,"CHAT_PUSH",fact -> {
            var body=fact.payload();
            redis.convertAndSend(channel,json.writeValueAsString(new Signal(fact.type(),fact.id(),
                    body.path("messageId").asLong(),body.path("readerId").asLong())));
            return true;
        });
    }

    @Bean
    public RedisMessageListenerContainer chatSubscription(RedisConnectionFactory factory) {
        var container=new RedisMessageListenerContainer();
        container.setConnectionFactory(factory);
        container.addMessageListener(this,new ChannelTopic(channel));
        return container;
    }

    @Override public void onChannelSubscribed(byte[] name,long count) {
        sockets.resync();
    }

    @Override public void onMessage(Message message,byte[] pattern) {
        try {
            Signal signal=json.readValue(new String(message.getBody(),StandardCharsets.UTF_8),Signal.class);
            ConversationChanged change=support.pushEvent(signal.type(),signal.conversationId(),signal.messageId(),signal.readerId());
            if (change!=null) sockets.enqueue(change);
        } catch (RuntimeException failure) {
            sockets.resync();
            throw failure;
        }
    }
}
