package com.enjoyrent.mq;


import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.MessageExt;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * RocketMQ延时消息消费演示程序，用于验证真实Broker的延时投递链路。
 * 负责订阅演示主题、打印消息标识、业务Key、消费时间和正文，并管理消费者生命周期。
 * 仅在显式运行main时连接MQ，不处理预约关单或资金业务。
 */
public class DelayMessageConsumer {
    /**
     * 启动演示消费者并持续等待消息，正常关闭或异常退出时释放客户端资源。
     *
     * @param args 命令行参数，当前演示不使用
     * @throws Exception MQ初始化、订阅、启动或等待过程失败
     */
    public static void main(String[] args) throws Exception {
//        预约订单超时topic
        String topic = "enjoy-rent-booking-payment-timeout";
        String group = "enjoy-rent-delay-consumer";
        /**
         * 实例化DefaultMQPushConsumer，通过构造函数接收group，作为groupName
         * 设置Consumer的NamesrvAddr地址，来指定NameServer地址
         * 设置如果无历史进度，应该是从头开始读取还是从末尾开始读取？通过setConsumeFromWhere（从哪消费）
         * 消费者去订阅某个主题，以及通过Tag去筛选，通过subscribe
         */
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group);
        consumer.setNamesrvAddr("127.0.0.1:9876");
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);

        consumer.subscribe(topic,"*");

        /**
         * 定义一个消息监听，通过定义接口MessageListenerConcurrently，具体是通过多态：接口变量 = 实现类对象 来创接口类型的变量
         * 上面的匿名实现类只需实现一个consumeMessage方法，可以采用lambda表达式
         * consumeMessage定义消费者收到消息后的业务处理
         * 目前只需要遍历messages列表，将每个message的MsgId，keys，当前时间（Instant.now()），body展示出来
         * 并且注意consumeMessage这个方法的返回值是ConsumeConcurrentlyStatus，这是个枚举类，所以需要返回SUCCESS
         */
        MessageListenerConcurrently listener = (messages, context) -> {
            for (MessageExt msg:messages){
                String id = msg.getMsgId();
                String keys = msg.getKeys();
                Instant instant = Instant.now();
                String msgBody = new String(msg.getBody(), StandardCharsets.UTF_8);

                System.out.printf("RECEIVED id=%s key=%s at=%s body=%s%n", id, keys, instant, msgBody);
            }
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        };


        /**
         * 消息监听接口MessageListenerConcurrently定义好之后，需要将这个监听注册到消费者中，通过registerMessageListener(messageListenerConcurrently)
         */
        consumer.registerMessageListener(listener);


        /**
         * 注册JVM关闭钩子，也就是当JVM正常关闭流程时，要去做什么事情，会去启动这项注册好的启动钩子
         * 首先通过Runtime.getRuntime()获取当前Java程序运行的对象，通过addShutdownHook(...)去注册清理任务
         * 需要当JVM关闭时，将消费者关闭，consumer::shutdown（方法引用），实际上就是consumer.shutdown()
         */
        Runtime.getRuntime().addShutdownHook(new Thread(consumer::shutdown));


        /**
         * 通过try-finally，尝试启动consumer，打印日志消息
         * 通过CountDownLatch来阻塞当前线程，让消费者一直保持运行，而非暂停
         * CountDownLatch是一个倒计数等待工具，new CountDownLatch(1).await();
         * CountDownLatch(1)初始计数为1
         * await会阻塞当前线程，等待计数变为0
         */
        try {
            consumer.start();
            System.out.println("Consumer starting...");
            new CountDownLatch(1).await();
        }finally {
            consumer.shutdown();
        }

        /**
         * 不管是控制流正常离开try，还是遇到异常，都会最后执行finally块中的代码
         * 需要consumer的shutdown()
         */

    }
}