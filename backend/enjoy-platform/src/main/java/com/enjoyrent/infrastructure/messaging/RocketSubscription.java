package com.enjoyrent.infrastructure.messaging;

/** 业务模块向单体消息客户端注册的 Topic、Tag、独立消费组和处理入口。 */
public record RocketSubscription(String topic, String tag, String group, String receiptLog, Handler handler, boolean ordered) {
    public RocketSubscription(String topic, String tag, String group, String receiptLog, Handler handler) {
        this(topic,tag,group,receiptLog,handler,false);
    }
    /** 消费者在业务事务提交后返回成功，过早到达的检查可请求稍后重投。 */
    @FunctionalInterface
    public interface Handler {
        /** 处理原消息 Key 和正文，返回是否可以向 Broker 确认。 */
        boolean receive(String key, byte[] body);
    }
}
