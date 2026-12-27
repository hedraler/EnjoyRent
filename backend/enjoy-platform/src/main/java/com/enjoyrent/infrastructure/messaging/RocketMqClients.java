package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.infrastructure.worker.WorkerOnly;
import com.enjoyrent.infrastructure.worker.WorkerLease;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.consumer.listener.MessageListenerOrderly;
import org.apache.rocketmq.client.consumer.listener.ConsumeOrderlyStatus;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 独立服务的 RocketMQ 连接与传输组件。负责注册业务订阅、一次确认的网络发送、连接重建和消费确认。 */
@Component
@RequiredArgsConstructor
@Slf4j
@ConditionalOnExpression("${app.booking.mq-enabled:false} or ${app.cache.property-events.enabled:false} or ${app.phase3.enabled:false} or ${app.phase4.enabled:false}")
@WorkerOnly
public class RocketMqClients {
    private final WorkerLease lease;
    private final ObjectProvider<RocketSubscription> subscriptions;
    private final ApplicationEventPublisher events;
    private final ObjectMapper json;

    private final ScheduledExecutorService connector = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("booking-mq-connect").factory());
    private final List<DefaultMQPushConsumer> consumers = new ArrayList<>();
    @Value("${app.booking.namesrv:127.0.0.1:9876}")
    private String namesrv;
    @Value("${app.booking.group-prefix:enjoy-rent-booking-v1}")
    private String group;
    private volatile DefaultMQProducer sender;
    private boolean closed;
    @Autowired(required = false)
    @Qualifier("bookingPaymentClock")
    private Clock paymentClock = Clock.systemUTC();

    /** Broker 可达且所有已启用的消费组完成注册，允许恢复已经提交的遗留任务。 */
    public record Ready() {}

    /** 判断当前进程是否已跨过首次就绪屏障。 */
    public boolean isReady() {
        return sender != null;
    }

    /** 独立于 Web 应用的启动结果，在后台尝试首次连接。 */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        connector.execute(this::connect);
    }

    /** 连接失败后只调度下一次连接尝试。首次就绪事件在本实例仅发布一次。 */
    private synchronized void connect() {
        if (closed || sender != null) {
            return;
        }
        String instance = "enjoy-rent-" + UUID.randomUUID();
        var producer = new DefaultMQProducer(group + "-producer");
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName(instance);
        producer.setRetryTimesWhenSendFailed(0);
        try {
            lease.require();
            producer.start();
            var routes = subscriptions.orderedStream().toList();
            requireReachableBroker(producer, routes);
            for (var route : routes) {
                var consumer = consumer(route, instance);
                consumers.add(consumer);
                consumer.start();
            }
        } catch (Exception failure) {
            shutdownConsumers();
            producer.shutdown();
            log.warn("BOOKING_MQ_CONNECT_FAILED，下次连接将在十秒后尝试", failure);
            if (!connector.isShutdown()) {
                connector.schedule(this::connect, 10, TimeUnit.SECONDS);
            }
            return;
        }
        sender = producer;
        events.publishEvent(new Ready());
    }

    /** 通过任一已注册业务主题查询真实 Broker 偏移量，允许其他主题的发送独立报告故障。 */
    private void requireReachableBroker(DefaultMQProducer producer, List<RocketSubscription> routes) throws Exception {
        Exception last = new IllegalStateException("未注册 MQ 订阅");
        var topics = new java.util.LinkedHashSet<String>();
        routes.forEach(route -> topics.add(route.topic()));
        if (topics.isEmpty()) throw new IllegalStateException("未注册事件通道");
        for (String topic : topics) {
            try {
                var queues = producer.fetchPublishMessageQueues(topic);
                producer.maxOffset(queues.getFirst());
                return;
            } catch (Exception failure) {
                last = failure;
            }
        }
        throw last;
    }

    /** 创建仅负责一项订阅的推送客户端，由该业务模块决定消息是否已处理。 */
    private DefaultMQPushConsumer consumer(RocketSubscription route, String instance) throws Exception {
        var consumer = new DefaultMQPushConsumer(route.group());
        consumer.setNamesrvAddr(namesrv);
        consumer.setInstanceName(instance);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setConsumeThreadMin(2);
        consumer.setConsumeThreadMax(4);
        consumer.subscribe(route.topic(), route.tag());
        if(route.ordered()) {
            // Never move an uncommitted head to another queue after a finite retry budget.
            consumer.setMaxReconsumeTimes(Integer.MAX_VALUE);
            consumer.registerMessageListener((MessageListenerOrderly) (messages,context)->{
                if(consume(route,messages)==ConsumeConcurrentlyStatus.CONSUME_SUCCESS)
                    return ConsumeOrderlyStatus.SUCCESS;
                context.setSuspendCurrentQueueTimeMillis(1000);
                return ConsumeOrderlyStatus.SUSPEND_CURRENT_QUEUE_A_MOMENT;
            });
        } else {
            consumer.registerMessageListener((MessageListenerConcurrently) (messages, context) -> consume(route, messages));
        }
        return consumer;
    }

    /** 将每条消息交给订阅者，记录投递次数；消费失败按原消费组重试、最终进入死信。 */
    private ConsumeConcurrentlyStatus consume(RocketSubscription route, List<MessageExt> messages) {
        for (var message : messages) {
            try {
                lease.require();
                if (!route.handler().receive(message.getKeys(), message.getBody())) {
                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                }
                log.info("{} id={} key={} deliveryAttempt={}", route.receiptLog(),
                        message.getMsgId(), message.getKeys(), message.getReconsumeTimes() + 1);
            } catch (RuntimeException failure) {
                log.warn("MQ_CONSUME_FAILED group={} key={} deliveryAttempt={} reason={}", route.group(),
                        message.getKeys(), message.getReconsumeTimes() + 1, failure.getClass().getSimpleName());
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        }
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }

    /** 使用应用序列化配置发送普通事件，返回 Broker 明确确认的消息编号。 */
    public String sendJson(String topic, String tag, String key, Object payload) throws Exception {
        return send(new Message(topic, tag, json.writeValueAsBytes(payload)), key);
    }

    // Both dev and exercise have one broker with exactly four permanent partitions.
    // Shrinking or expanding the route needs a drained topic and a coordinated change.
    static MessageQueue partition(List<MessageQueue> queues,String stream) {
        if(queues.size()!=4 || queues.stream().map(MessageQueue::getBrokerName).distinct().count()!=1
                || queues.stream().map(MessageQueue::getQueueId).distinct().count()!=4
                || queues.stream().anyMatch(q->q.getQueueId()<0 || q.getQueueId()>=4))
            throw new IllegalStateException("Unexpected facts route");
        int id=Math.floorMod(stream.hashCode(),4);
        return queues.stream().filter(q->q.getQueueId()==id).findFirst().orElseThrow();
    }

    public String sendOrdered(String topic,String tag,String key,Object payload,String stream) throws Exception {
        var producer=sender;
        if(producer==null)throw new IllegalStateException("MQ unavailable");
        var message=new Message(topic,tag,json.writeValueAsBytes(payload));
        message.setKeys(key);
        lease.require();
        var result=producer.send(message,(queues,m,arg)->partition(queues,(String)arg),stream);
        if(result.getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("Unconfirmed partition send");
        return result.getMsgId();
    }

    /** 按原始绝对时间发送定时消息，迟到的任务尽快送达。 */
    public String sendAt(String topic, String tag, String key, byte[] body, Instant deadline) throws Exception {
        Message message = new Message(topic, tag, body);
        message.setDeliverTimeMs(Math.max(paymentClock.millis() + 1, deadline.toEpochMilli()));
        return send(message, key);
    }

    /** 在 SQL 重试范围外执行一次 Broker 调用。 */
    private String send(Message message, String key) throws Exception {
        var producer = sender;
        if (producer == null) {
            throw new IllegalStateException("MQ 客户端尚未就绪");
        }
        lease.require();
        message.setKeys(key);
        var result = producer.send(message);
        if (result.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("Broker 未确认发送 " + result.getSendStatus());
        }
        return result.getMsgId();
    }

    /** 清理全部或部分启动的消费组实例。 */
    private void shutdownConsumers() {
        consumers.forEach(DefaultMQPushConsumer::shutdown);
        consumers.clear();
    }

    /** 应用退出时取消连接重试并归还所有 MQ 客户端资源。 */
    @PreDestroy
    public synchronized void close() {
        closed = true;
        connector.shutdownNow();
        var producer = sender;
        sender = null;
        shutdownConsumers();
        if (producer != null) {
            producer.shutdown();
        }
    }
}
