package com.enjoyrent.booking.mq;

import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.common.business.BusinessStore;
import jakarta.annotation.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.*;
import org.apache.rocketmq.client.producer.*;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** 预约付款超时的RocketMQ适配器，负责持久发件箱投递和真实延时消息消费。发送确认后才标记发件箱，宕机导致的重复消息交由数据库状态与资金幂等处理；数据库补查提供恢复保障。 */
@Component @RequiredArgsConstructor @Slf4j
@ConditionalOnProperty(name="app.booking.mq-enabled",havingValue="true")
public class BookingMq {
    private final BusinessStore db;
    private final BookingService bookings;
    private final PlatformTransactionManager transactions;
    @Value("${app.booking.namesrv:127.0.0.1:9876}") private String namesrv;
    @Value("${app.booking.topic:enjoy-rent-booking-payment-timeout}") private String topic;
    @Value("${app.booking.group-prefix:enjoy-rent-booking-v1}") private String group;
    private DefaultMQProducer producer;
    private DefaultMQPushConsumer consumer;
    /** 启动真实MQ客户端，订阅业务专用Tag，不接收历史演示程序正文。 */
    @PostConstruct public void start() throws Exception {
        producer=new DefaultMQProducer(group+"-producer");producer.setNamesrvAddr(namesrv);
        consumer=new DefaultMQPushConsumer(group+"-consumer");consumer.setNamesrvAddr(namesrv);consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);consumer.subscribe(topic,"BOOKING_V1");consumer.setConsumeMessageBatchMaxSize(1);
        consumer.registerMessageListener((MessageListenerConcurrently)(messages,context)->{
            try{for(var message:messages){String value=new String(message.getBody(),StandardCharsets.UTF_8);if(!value.matches("[1-9][0-9]{0,17}")){log.error("拒绝非法预约超时消息，messageId={}",message.getMsgId());return ConsumeConcurrentlyStatus.RECONSUME_LATER;}long id=Long.parseLong(value);if(!bookings.timeoutFromMessage(id))return ConsumeConcurrentlyStatus.RECONSUME_LATER;log.info("BOOKING_TIMEOUT_RECEIVED id={} key={} at={}",message.getMsgId(),message.getKeys(),Instant.now());}return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;}
            catch(RuntimeException e){log.warn("预约超时消费失败，将由MQ重投",e);return ConsumeConcurrentlyStatus.RECONSUME_LATER;}
        });
        try{producer.start();consumer.start();}catch(Exception e){close();throw e;}
    }
    /** 持久发件箱按批投递，先发送再标记，未确认成功的记录保留重试。 */
    @Scheduled(fixedDelayString="${app.booking.outbox-delay-ms:5000}",initialDelay=5000)
    public void dispatch(){for(var row:db.list("SELECT * FROM booking_outbox WHERE sent=FALSE ORDER BY booking_id LIMIT 100")){
        long id=row.number("booking_id");try{
            Message message=new Message(topic,"BOOKING_V1",Long.toString(id).getBytes(StandardCharsets.UTF_8));message.setKeys("BOOKING_"+id);message.setDeliverTimeMs(Math.max(System.currentTimeMillis()+1000,row.time("deliver_at").toEpochMilli()));
            SendResult result=producer.send(message);if(result.getSendStatus()!=SendStatus.SEND_OK)throw new IllegalStateException("MQ未确认发送成功");
            new TransactionTemplate(transactions).executeWithoutResult(state->db.update("UPDATE booking_outbox SET sent=TRUE,sent_at=UTC_TIMESTAMP(3),attempts=attempts+1 WHERE booking_id=?",id));
            log.info("BOOKING_TIMEOUT_SENT id={} key={} target={}",result.getMsgId(),message.getKeys(),row.time("deliver_at"));
        }catch(Exception e){log.warn("预约超时消息发送未完成，bookingId={}，发件箱保留",id,e);}
    }}
    /** 关闭消费者和生产者，确保临时验收结束后不保留后台MQ线程。 */
    @PreDestroy public void close(){if(consumer!=null)consumer.shutdown();if(producer!=null)producer.shutdown();}
}
