package com.enjoyrent.infrastructure.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.SubscriptionListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Start asynchronously so public database reads remain available while Redis is offline. */
final class CacheInvalidationSubscription implements MessageListener, SubscriptionListener, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(CacheInvalidationSubscription.class);
    private final RedisMessageListenerContainer container = new RedisMessageListenerContainer();
    private final Runnable clear;
    private final Consumer<String> receive;
    private final ScheduledExecutorService startup = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("cache-subscribe").daemon().factory());
    private final java.util.concurrent.ExecutorService dispatch = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("cache-invalidation").daemon().factory());
    private volatile boolean confirmed;
    private volatile boolean closed;

    CacheInvalidationSubscription(RedisConnectionFactory factory, String channel, Runnable clear, Consumer<String> receive) {
        this.clear = clear;
        this.receive = receive;
        container.setConnectionFactory(factory);
        container.setBeanName("business-cache");
        container.setTaskExecutor(dispatch);
        container.setRecoveryInterval(1000);
        container.addMessageListener(this, new ChannelTopic(channel));
        container.afterPropertiesSet();
        startup.scheduleWithFixedDelay(this::connect, 0, 1, TimeUnit.SECONDS);
    }

    private void connect() {
        if (closed || container.isRunning()) return;
        try { container.start(); }
        catch (RuntimeException e) {
            if (!closed) {
                log.warn("业务缓存订阅初始化失败，稍后重连：{}", e.toString());
                container.stop();
            }
        }
    }

    @Override public void onMessage(Message message, byte[] pattern) {
        if (!closed) receive.accept(new String(message.getBody(), StandardCharsets.UTF_8));
    }

    @Override public void onChannelSubscribed(byte[] channel, long count) {
        if (closed) return;
        clear.run(); // A disconnect can lose arbitrarily many broadcasts, including ones with different keys.
        confirmed = true;
    }

    boolean ready() { return !closed && confirmed && container.isListening(); }

    @Override public void close() {
        closed = true;
        startup.shutdownNow();
        try { container.destroy(); }
        catch (Exception failure) { log.warn("关闭业务缓存订阅失败", failure); }
        finally {
            dispatch.shutdownNow();
            clear.run();
        }
    }
}
