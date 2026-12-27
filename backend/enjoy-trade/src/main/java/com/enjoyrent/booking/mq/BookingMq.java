package com.enjoyrent.booking.mq;

import com.enjoyrent.infrastructure.worker.WorkerOnly;

import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.infrastructure.messaging.MessageSqlStep;
import com.enjoyrent.infrastructure.messaging.RocketMqClients;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

/** 预约模块消息适配器，定义接受事件和付款检查的发送契约，并将收到的付款检查交回预约服务加锁复核。 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.booking.mq-enabled", havingValue = "true")
@WorkerOnly
public class BookingMq {
    private final BookingService bookings;
    private final MessageSqlStep sql;
    private final RocketMqClients clients;
    @Value("${app.booking.topic:enjoy-rent-booking-payment-timeout}")
    private String timeoutTopic;
    @Value("${app.booking.notice-topic:enjoy-rent-booking-events}")
    private String noticeTopic;

    /** 通知提交后入口首次就绪恢复与即时投递之间的交接状态。 */
    public boolean isReady() {
        return clients.isReady();
    }

    /** 组装普通接受事件或保留原十进制正文的付款超时消息。 */
    public String send(BookingOutbox.Task task, BookingOutbox.Delivery delivery) throws Exception {
        if (task.isNotice()) {
            return clients.sendJson(noticeTopic, "BOOKING_ACCEPTED", task.key(), delivery.notice());
        }
        return clients.sendAt(timeoutTopic, "BOOKING_V1", task.key(),
                Long.toString(task.bookingId()).getBytes(StandardCharsets.US_ASCII), delivery.deadline());
    }

    /** 向共用客户端注册原有付款超时消费组和 Tag。 */
    @Bean
    public RocketSubscription bookingTimeoutSubscription(
            @Value("${app.booking.group-prefix:enjoy-rent-booking-v1}") String group) {
        return new RocketSubscription(timeoutTopic, "BOOKING_V1", group + "-consumer",
                "BOOKING_TIMEOUT_RECEIVED", this::checkTimeout);
    }

    /** 规范化预约 ID，交给原业务事务判断是否应关闭或释放预算。 */
    private boolean checkTimeout(String key, byte[] body) {
        String value = new String(body, StandardCharsets.US_ASCII);
        if (!value.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("预约超时消息正文无效");
        }
        var task = new BookingOutbox.Task(Long.parseLong(value), null);
        if (!task.key().equals(key)) {
            throw new IllegalArgumentException("预约超时消息 Key 不匹配");
        }
        return sql.run(task, "check-timeout", () -> bookings.timeoutFromMessage(task.bookingId()));
    }
}
