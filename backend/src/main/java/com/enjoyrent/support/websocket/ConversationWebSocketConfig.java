package com.enjoyrent.support.websocket;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.util.Arrays;

/**
 * 咨询WebSocket的接入配置，注册同端口文本连接和明确允许的浏览器来源。
 * 配置有界推送线程池，处理器独立管理连接检查和资源释放。
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocket
@RequiredArgsConstructor
public class ConversationWebSocketConfig implements WebSocketConfigurer {
    private final ConversationWebSocketHandler handler;
    @Value("${app.conversations.allowed-origins:}")
    private String allowedOrigins;

    /** 注册原生WebSocket地址，来源为空时使用框架的同源规则。 */
    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        String[] origins = Arrays.stream(allowedOrigins.split(",")).map(String::trim)
                .filter(origin -> !origin.isEmpty()).toArray(String[]::new);
        if (Arrays.stream(origins).anyMatch(origin -> origin.contains("*"))) {
            throw new IllegalArgumentException("咨询WebSocket必须使用明确的允许来源");
        }
        registry.addHandler(handler, "/ws/conversations").setAllowedOrigins(origins);
    }

    /** 创建有界推送线程池，避免慢连接阻塞保存消息的HTTP或WebSocket请求。 */
    @Bean
    static ThreadPoolTaskExecutor conversationPushExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(256);
        executor.setThreadNamePrefix("conversation-push-");
        return executor;
    }

}
