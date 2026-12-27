package com.enjoyrent.booking.job;

import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.booking.service.RentService;
import com.enjoyrent.common.business.BusinessStore;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.function.LongConsumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;

/** 预约相关的数据库补查任务，负责恢复遗漏付款超时、意向超时、七天退款和奖励到期处理。每个对象通过独立领域事务重新校验状态，与MQ重复触发仍保持幂等。 */
@Configuration @RequiredArgsConstructor @Slf4j
@ConditionalOnProperty(name="app.booking.jobs-enabled",havingValue="true",matchIfMissing=true)
public class BookingJobs {
    private static final int BATCH_SIZE = 100;
    private final BusinessStore db;
    private final BookingService bookings;
    private final LeaseService leases;
    private final RewardService rewards;
    private final RentService rents;
    private final EnumMap<Queue, Cursor> cursors = new EnumMap<>(Queue.class);

    /** 每类任务独立扫描一页。手动触发与定时执行共用本实例的进度，重启后从最早待处理项重新核验。 */
    @Scheduled(fixedDelayString = "${app.booking.scan-delay-ms:30000}", initialDelayString = "${app.booking.scan-delay-ms:30000}")
    public synchronized void scan() {
        each(Queue.PAYMENT, bookings::timeout);
        each(Queue.INTENT, leases::expire);
        each(Queue.REFUND, bookings::refundDue);
        each(Queue.REWARD, rewards::settle);
        each(Queue.REMINDER, rents::remind);
        each(Queue.CONTRACT, rents::endDue);
    }

    /** 单行失败继续执行本页，记录失败编号和首个异常。失败行保留原状态，下一轮再从头重试。 */
    private void each(Queue queue, LongConsumer work) {
        List<Long> failures = new ArrayList<>();
        RuntimeException first = null;
        for (var row : page(queue)) {
            long id = row.number("id");
            try {
                work.accept(id);
            } catch (RuntimeException failure) {
                failures.add(id);
                if (first == null) {
                    first = failure;
                }
            }
        }
        if (first != null) {
            log.warn("业务补查失败，类别={}，待重试编号={}，首个异常如下", queue, failures, first);
        }
    }

    /** 固定本轮的数据库截止时间，按到期值和编号续查。上一页刚好满且已到末尾时，直接开启下一轮。 */
    private List<BusinessStore.Row> page(Queue queue) {
        Cursor cursor = cursors.get(queue);
        var rows = cursor == null ? db.list(queue.first(db.postgres()))
                : db.list(queue.next(db.postgres()), cursor.cutoff(), cursor.due(), cursor.due(), cursor.id());
        if (cursor != null && rows.isEmpty()) {
            cursor = null;
            rows = db.list(queue.first(db.postgres()));
        }
        if (rows.size() == BATCH_SIZE) {
            var last = rows.getLast();
            Object cutoff = cursor == null ? last.values().get("cutoff_value") : cursor.cutoff();
            cursors.put(queue, new Cursor(cutoff, last.values().get("due_value"), last.number("id")));
        } else {
            cursors.remove(queue);
        }
        return rows;
    }

    /** 沿用 JDBC 原始日期或时间类型，合同按本地日历日比较，其余任务按数据库时间比较。 */
    private record Cursor(Object cutoff, Object due, long id) { }

    /** 固定补查范围和到期条件。停用期间不发起资金结算，恢复启用后仍由奖励事务复核原预留。 */
    private enum Queue {
        PAYMENT("payment_deadline", "CURRENT_TIMESTAMP(3)", "booking b WHERE b.status='ACCEPTED'"),
        INTENT("deadline", "CURRENT_TIMESTAMP(3)", "lease_intent b WHERE b.status='DRAFT'"),
        REFUND("arrived_at", "CURRENT_TIMESTAMP(3)-INTERVAL 7 DAY", """
                booking b JOIN booking_payment p ON p.booking_id=b.id
                WHERE b.status='ARRIVED' AND p.status='PAID'
                AND NOT EXISTS (SELECT 1 FROM lease_intent i WHERE i.booking_id=b.id AND i.status='ACTIVE')
                """),
        REWARD("eligible_at", "CURRENT_TIMESTAMP(3)", """
                reward_claim b
                JOIN trade_party payer ON payer.id=b.owner_user_id AND payer.enabled=TRUE
                JOIN trade_party creator ON creator.id=b.creator_user_id AND creator.enabled=TRUE
                WHERE b.status='WAITING'
                """),
        REMINDER("due_at", "CURRENT_TIMESTAMP(3)", """
                rent_bill b JOIN lease_contract c ON c.id=b.contract_id
                WHERE b.status='PENDING' AND b.notified_at IS NULL AND c.status IN ('ACTIVE','ENDED')
                """),
        CONTRACT("end_date", "DATE(CURRENT_TIMESTAMP(3)+INTERVAL 8 HOUR)", "lease_contract b WHERE b.status='ACTIVE'");

        private final String firstPage,firstPagePg,nextPage,nextPagePg;
        String first(boolean postgres) {return postgres?firstPagePg:firstPage;}
        String next(boolean postgres) {return postgres?nextPagePg:nextPage;}

        /** 仅由上面的固定表、列和条件构造查询。翻页值都由 JDBC 参数绑定，跳过已扫描的失败行。 */
        Queue(String column, String cutoff, String source) {
            String due = "b." + column;
            String select = "SELECT b.id," + due + " AS due_value," + cutoff + " AS cutoff_value FROM "
                    + source + " AND " + due + "<=";
            String order = " ORDER BY " + due + ",b.id LIMIT " + BATCH_SIZE;
            firstPage = select + cutoff + order;
            String pgCutoff = switch(column){
                case "arrived_at" -> "statement_timestamp()-interval '7 days'";
                case "end_date" -> "CAST(statement_timestamp() AT TIME ZONE 'Asia/Shanghai' AS date)";
                default -> "statement_timestamp()";
            };
            String pgSelect = "SELECT b.id," + due + " AS due_value," + pgCutoff + " AS cutoff_value FROM "
                    + source + " AND " + due + "<=";
            firstPagePg = pgSelect + pgCutoff + order;
            nextPagePg = pgSelect + "? AND (" + due + ">? OR (" + due + "=? AND b.id>?))" + order;
            nextPage = select + "? AND (" + due + ">? OR (" + due + "=? AND b.id>?))" + order;
        }
    }
}
