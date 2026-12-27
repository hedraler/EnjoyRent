package com.enjoyrent.booking.mq;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.enjoyrent.infrastructure.messaging.MessageTask;
import java.time.Instant;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 预约发件箱，保存付款到期和接受通知两项独立任务，并按原始审计还原投递内容。 */
@Repository
@RequiredArgsConstructor
public class BookingOutbox {
    private final JdbcTemplate jdbc;

    /** 提交后交给后台的预约与接受审计标识。 */
    public record Accepted(long bookingId, Long operationEventId) {}

    /** 单个可恢复任务。即时通知引用原接受审计，付款超时仅引用预约。 */
    public record Task(long bookingId, Long noticeEventId) implements MessageTask {
        /** 日志中的业务主键为本次预约编号。 */
        @Override
        public long aggregateId() {
            return bookingId;
        }

        /** 区分接受通知与付款超时任务。 */
        @Override
        public String kind() {
            return isNotice() ? "NOTICE" : "TIMEOUT";
        }

        /** 判断该任务是否发送普通接受通知。 */
        public boolean isNotice() {
            return noticeEventId != null;
        }

        /** 构造跨进程重启稳定的消息 Key。 */
        public String key() {
            return isNotice() ? "BOOKING_ACCEPTED_" + noticeEventId : "BOOKING_" + bookingId;
        }
    }

    /** 对外发布的一版接受事实，保留当时的租客、截止时间及审计关联。 */
    public record Notice(String eventId, String eventType, int schemaVersion, long operationEventId,
                         long bookingId, long tenantUserId,
                         @JsonFormat(shape = JsonFormat.Shape.STRING) Instant occurredAt,
                         @JsonFormat(shape = JsonFormat.Shape.STRING) Instant paymentDeadline) {}

    /** 单项任务读取时的发送状态和原始内容。延时任务只用绝对截止时间。 */
    public record Delivery(boolean sent, Instant deadline, Notice notice) {}

    /** 在接受事务中读取刚保存的截止时间，同时登记两项任务或仅登记旧版超时任务。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void register(long bookingId, Long eventId) {
        int count = jdbc.update("""
                INSERT INTO booking_outbox(booking_id, deliver_at, accept_notice_event_id, accept_notice_status)
                SELECT id, payment_deadline, ?, ? FROM booking WHERE id=? AND status='ACCEPTED'
                """, eventId, eventId == null ? null : "PENDING", bookingId);
        if (count != 1) {
            throw new IllegalStateException("接受预约的发件箱登记失败 " + bookingId);
        }
    }

    /** 对单个任务读取原始接受事实。已完成任务也可用于重投消费端校验。 */
    public Delivery load(Task task) {
        if (!task.isNotice()) {
            return jdbc.queryForObject("SELECT sent, deliver_at FROM booking_outbox WHERE booking_id=?",
                    (rs, i) -> new Delivery(rs.getBoolean("sent"), rs.getTimestamp("deliver_at").toInstant(), null),
                    task.bookingId());
        }
        return jdbc.queryForObject("""
                SELECT o.accept_notice_status, o.deliver_at, b.tenant_user_id, e.created_at
                FROM booking_outbox o
                JOIN booking b ON b.id=o.booking_id
                JOIN operation_event e ON e.id=o.accept_notice_event_id AND e.subject_type='BOOKING'
                    AND e.subject_id=o.booking_id AND e.action='ACCEPT'
                WHERE o.booking_id=? AND o.accept_notice_event_id=?
                """, (rs, i) -> {
            Instant deadline = rs.getTimestamp("deliver_at").toInstant();
            Notice notice = new Notice(task.key(), "BookingAccepted", 1, task.noticeEventId(), task.bookingId(),
                    rs.getLong("tenant_user_id"), rs.getTimestamp("created_at").toInstant(), deadline);
            return new Delivery("SENT".equals(rs.getString("accept_notice_status")), deadline, notice);
        }, task.bookingId(), task.noticeEventId());
    }

    /** 仅回写本项任务。零行更新需要确认相同任务已经完成。 */
    public void markSent(Task task) {
        int changed;
        if (task.isNotice()) {
            changed = jdbc.update("""
                    UPDATE booking_outbox SET accept_notice_status='SENT'
                    WHERE booking_id=? AND accept_notice_event_id=? AND accept_notice_status='PENDING'
                    """, task.bookingId(), task.noticeEventId());
        } else {
            changed = jdbc.update("""
                    UPDATE booking_outbox SET sent=TRUE, sent_at=CURRENT_TIMESTAMP(3), attempts=attempts+1
                    WHERE booking_id=? AND sent=FALSE
                    """, task.bookingId());
        }
        if (changed == 0 && !load(task).sent()) {
            throw new IllegalStateException("发送标记与原任务不符 " + task.key());
        }
    }

    /** 读取本轮启动恢复的上界，之后新提交的任务仍由提交事件唤醒。 */
    public long highWatermark() {
        return jdbc.queryForObject("SELECT COALESCE(MAX(booking_id),0) FROM booking_outbox", Long.class);
    }

    /** 按主键游标分页选取一个类别的遗留任务，历史空通知状态自然跳过。 */
    public List<Task> pending(boolean notice, long after, long upper) {
        String where = notice ? "accept_notice_status='PENDING'" : "sent=FALSE";
        return jdbc.query("SELECT booking_id, accept_notice_event_id FROM booking_outbox WHERE " + where
                        + " AND booking_id>? AND booking_id<=? ORDER BY booking_id LIMIT 100",
                (rs, i) -> new Task(rs.getLong("booking_id"),
                        notice ? rs.getObject("accept_notice_event_id", Long.class) : null), after, upper);
    }

    /** 按原始消息 Key 精确定位运维恢复对象。 */
    public Task find(String key) {
        boolean notice = key.startsWith("BOOKING_ACCEPTED_");
        String prefix = notice ? "BOOKING_ACCEPTED_" : "BOOKING_";
        if (!key.startsWith(prefix) || !key.substring(prefix.length()).matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("预约任务标识格式不正确");
        }
        long id = Long.parseLong(key.substring(prefix.length()));
        if (notice) {
            Long bookingId = jdbc.queryForObject(
                    "SELECT booking_id FROM booking_outbox WHERE accept_notice_event_id=?", Long.class, id);
            return new Task(bookingId, id);
        }
        Task task = new Task(id, null);
        load(task);
        return task;
    }
}
