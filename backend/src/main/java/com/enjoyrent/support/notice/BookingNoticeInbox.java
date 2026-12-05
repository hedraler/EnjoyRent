package com.enjoyrent.support.notice;

import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.infrastructure.messaging.MessageSqlStep;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import java.sql.Timestamp;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.ObjectMapper;

/** 租客接受通知的消费入口。按原始审计核对事件数据和接收者，在独立事务中幂等写入收件箱。 */
@Service
@RequiredArgsConstructor
public class BookingNoticeInbox {
    private final BookingOutbox outbox;
    private final MessageSqlStep sql;
    private final JdbcTemplate jdbc;

    /** 注册站内信专用订阅，确认由收件事务的提交结果决定。 */
    @Bean
    @ConditionalOnExpression("${app.booking.mq-enabled:false} and ${app.booking.notice-consumer-enabled:true}")
    public RocketSubscription bookingNoticeSubscription(
            @Value("${app.booking.notice-topic:enjoy-rent-booking-events}") String topic,
            @Value("${app.booking.notice-group:enjoy-rent-business-notice-v1}") String group, ObjectMapper json) {
        return new RocketSubscription(topic, "BOOKING_ACCEPTED", group, "BOOKING_ACCEPTED_RECEIVED", (key, body) -> {
            receive(key, json.readValue(body, BookingOutbox.Notice.class));
            return true;
        });
    }

    /** 核实持久化的原接受事实，新写入或确认同一接收记录后才允许确认消费。 */
    public void receive(String key, BookingOutbox.Notice notice) {
        var task = new BookingOutbox.Task(notice.bookingId(), notice.operationEventId());
        if (!task.key().equals(key) || !key.equals(notice.eventId())) {
            throw new IllegalArgumentException("接受通知 Key 与事件不匹配");
        }
        sql.run(task, "write-inbox", () -> {
            if (!notice.equals(outbox.load(task).notice())) {
                throw new IllegalArgumentException("接受通知与数据库原始事件不匹配");
            }
            try {
                jdbc.update("""
                        INSERT INTO notification(user_id,event_id,title,subject_type,subject_id,created_at)
                        VALUES(?,?,'看房预约有新进度','BOOKING',?,?)
                        """, notice.tenantUserId(), notice.operationEventId(), notice.bookingId(),
                        Timestamp.from(notice.occurredAt()));
            } catch (DuplicateKeyException duplicate) {
                int matching = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM notification
                        WHERE user_id=? AND event_id=? AND subject_type='BOOKING' AND subject_id=?
                        """, Integer.class, notice.tenantUserId(), notice.operationEventId(), notice.bookingId());
                if (matching != 1) {
                    throw duplicate;
                }
            }
            return null;
        });
    }
}
