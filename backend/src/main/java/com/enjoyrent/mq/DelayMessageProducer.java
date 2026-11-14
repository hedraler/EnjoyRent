package com.enjoyrent.mq;

import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * RocketMQ延时消息发送演示程序，用于验证真实Broker的定时投递能力。
 * 负责构造带唯一业务Key和十秒后投递时间的消息，同步发送、检查结果并释放生产者资源。
 * 延时由Broker执行，发送成功不代表消费者处理成功或预约超时业务已经完成。
 */
public class DelayMessageProducer {
    /**
     * 创建唯一业务Key并同步发送十秒延时消息，要求返回SEND_OK，最后释放生产者资源。
     *
     * @param args 命令行参数，当前演示不使用
     * @throws Exception 客户端启动、发送失败或消息状态不符合预期
     */
    public static void main(String[] args) throws Exception{
//        与DelayMessageConsumer的topic一致
        String topic = "enjoy-rent-booking-payment-timeout";
        String group = "enjoy-rent-delay-demo-producer";

        DefaultMQProducer producer = new DefaultMQProducer(group);
        producer.setNamesrvAddr("127.0.0.1:9876");

        try {
//            启动生产者
            producer.start();

//            模拟预约编号，同时作为业务消息的key
//            每次会生成新的编号
            String bookingId = "DEMO" + UUID.randomUUID();

            long createdAt = System.currentTimeMillis();
            long deliverAt = createdAt + 10_000L;

//            正常body应为JSON结构，此处DEMO示例以String进行演示
            String body = "bookingId = " + bookingId + ", deliverAt = " + deliverAt;

//            生产者和消费者都采用UTF_8，避免乱码
            Message message = new Message(topic,body.getBytes(StandardCharsets.UTF_8));

            // 业务 Key 用于关联预约和消息，方便查询、排查。
            // 设置 Key 本身不会自动去重。
            message.setKeys(bookingId);

            // 指定允许投递的时间点：当前时间的 10 秒之后。
            // 等待由 Broker 完成，不需要生产者使用 Thread.sleep。
            message.setDeliverTimeMs(deliverAt);

            // 同步发送：等待 Broker 返回发送结果。
            // 这里返回成功，不代表消费者已经处理完成。
            SendResult result = producer.send(message);

            System.out.printf(
                    "SENT status=%s id=%s key=%s createdAt=%s deliverAt=%s%n",
                    result.getSendStatus(),
                    result.getMsgId(),
                    bookingId,
                    Instant.ofEpochMilli(createdAt),
                    Instant.ofEpochMilli(deliverAt)
            );

            // 本次演示要求明确收到 SEND_OK。
            // 其他返回状态需要排查，不能直接当作验证通过。
            if (result.getSendStatus() != SendStatus.SEND_OK) {
                throw new IllegalStateException(
                        "消息发送状态异常：" + result.getSendStatus()
                );
            }
        } finally {
            producer.shutdown();
        }
    }
}
