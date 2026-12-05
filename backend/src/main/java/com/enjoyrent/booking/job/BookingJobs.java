package com.enjoyrent.booking.job;

import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.booking.service.RentService;
import com.enjoyrent.common.business.BusinessStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;

/** 预约相关的数据库补查任务，负责恢复遗漏付款超时、意向超时、七天退款和奖励到期处理。每个对象通过独立领域事务重新校验状态，与MQ重复触发仍保持幂等。 */
@Configuration @EnableScheduling @RequiredArgsConstructor @Slf4j
@ConditionalOnProperty(name="app.booking.jobs-enabled",havingValue="true",matchIfMissing=true)
public class BookingJobs {
    private final BusinessStore db;
    private final BookingService bookings;
    private final LeaseService leases;
    private final RewardService rewards;
    private final RentService rents;
    /** 有界扫描待处理对象，每条失败留待下次重试，不吞掉整批后续工作。 */
    @Scheduled(fixedDelayString="${app.booking.scan-delay-ms:30000}",initialDelayString="${app.booking.scan-delay-ms:30000}")
    public void scan(){
        each("SELECT id FROM booking WHERE status='ACCEPTED' AND payment_deadline<=UTC_TIMESTAMP(3) ORDER BY payment_deadline,id LIMIT 100",bookings::timeout);
        each("SELECT id FROM lease_intent WHERE status='DRAFT' AND deadline<=UTC_TIMESTAMP(3) ORDER BY deadline,id LIMIT 100",leases::expire);
        each("""
                SELECT b.id FROM booking b JOIN booking_payment p ON p.booking_id=b.id
                WHERE b.status='ARRIVED' AND b.arrived_at<=UTC_TIMESTAMP(3)-INTERVAL 7 DAY AND p.status='PAID'
                  AND NOT EXISTS (SELECT 1 FROM lease_intent i WHERE i.booking_id=b.id AND i.status='ACTIVE')
                ORDER BY b.arrived_at,b.id LIMIT 100
                """,bookings::refundDue);
        each("SELECT id FROM reward_claim WHERE status='WAITING' AND eligible_at<=UTC_TIMESTAMP(3) ORDER BY eligible_at,id LIMIT 100",rewards::settle);
        each("SELECT b.id FROM rent_bill b JOIN lease_contract c ON c.id=b.contract_id WHERE b.status='PENDING' AND b.notified_at IS NULL AND b.due_at<=UTC_TIMESTAMP(3) AND c.status IN ('ACTIVE','ENDED') ORDER BY b.due_at,b.id LIMIT 100",rents::remind);
        each("SELECT id FROM lease_contract WHERE status='ACTIVE' AND end_date<=DATE(UTC_TIMESTAMP(3)+INTERVAL 8 HOUR) ORDER BY end_date,id LIMIT 100",rents::endDue);
    }
    /** 执行固定SQL选出的领域任务，只记录业务编号和异常以便补查恢复。 */
    private void each(String sql,java.util.function.LongConsumer work){for(var row:db.list(sql)){long id=row.number("id");try{work.accept(id);}catch(RuntimeException e){log.warn("业务补查失败，id={}，下次继续重试",id,e);}}}
}
