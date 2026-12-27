package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.Booking;
import com.enjoyrent.booking.dto.BookingContracts.Reschedule;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.TradeFacts;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 同一预约上的时间协商，复用房源、预约的加锁顺序和版本，保持原付款期限与奖励快照。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class BookingRescheduleService {
    private final BusinessStore db;
    private final BookingService bookings;
    private final TradeFacts events;

    /** 受理看房时间变更并保留首次预约时间供幂等核对。房东接受前由租客直接修改，接受后先记录提议。 */
    public Booking request(long id, Reschedule input, BusinessActor actor) {
        var row=locked(id,input.version(),actor);
        boolean direct="REQUESTED".equals(row.text("status"));
        if(direct) bookings.tenant(row,actor);
        else requireOpen(row);
        var starts=input.startsAt().truncatedTo(ChronoUnit.MILLIS);
        if(starts.equals(row.time("starts_at")))throw bad("请选择不同的看房时间");
        requireFuture(starts);
        var pending=pending(id);
        if(pending!=null && !tooClose(pending.time("starts_at")))throw conflict("已有改约提议，请先处理");
        // 首次写入时记住最初的预约请求，后续改期不能破坏原创建请求的幂等校验。
        db.update((db.postgres() ? """
                INSERT INTO booking_reschedule(booking_id,requested_starts_at,proposed_by_user_id,starts_at,reason,status)
                VALUES(?,?,?,?,?,?)
                ON CONFLICT(booking_id) DO UPDATE SET proposed_by_user_id=EXCLUDED.proposed_by_user_id,starts_at=EXCLUDED.starts_at,
                    reason=EXCLUDED.reason,status=EXCLUDED.status
                """ : """
                INSERT INTO booking_reschedule(booking_id,requested_starts_at,proposed_by_user_id,starts_at,reason,status)
                VALUES(?,?,?,?,?,?) AS proposed
                ON DUPLICATE KEY UPDATE proposed_by_user_id=proposed.proposed_by_user_id,starts_at=proposed.starts_at,
                    reason=proposed.reason,status=proposed.status
                """),id,Timestamp.from(row.time("starts_at")),actor.userId(),Timestamp.from(starts),input.reason(),
                direct?"ACCEPTED":"PENDING");
        if(direct) changeTime(id,starts);
        else advance(id);
        events.event(actor,"BOOKING",id,direct?"RESCHEDULE":"RESCHEDULE_REQUEST",
                row.time("starts_at")+" → "+starts+"，"+input.reason());
        return bookings.detail(id,actor);
    }

    /** 仅允许对方接受或拒绝、提议人撤回。接受时重新检查提前量，只有通过检查才改动原定时间。 */
    public Booking decide(long id, String decision, long version, BusinessActor actor) {
        var row=locked(id,version,actor);
        requireOpen(row);
        var proposal=pending(id);
        if(proposal==null)throw conflict("改约提议已处理或失效");
        boolean proposer=actor.userId()==proposal.number("proposed_by_user_id");
        String status=switch(decision) {
            case "accept" -> "ACCEPTED";
            case "reject" -> "REJECTED";
            case "cancel" -> "WITHDRAWN";
            default -> throw bad("改约操作不合法");
        };
        if(proposer!="WITHDRAWN".equals(status))throw forbidden();
        Instant starts=proposal.time("starts_at");
        if("ACCEPTED".equals(status)) {
            if(tooClose(starts)) throw conflict("提议的时间已不足15分钟，请重新协商");
            changeTime(id,starts);
        } else advance(id);
        db.update("UPDATE booking_reschedule SET status=? WHERE booking_id=?",status,id);
        events.event(actor,"BOOKING",id,"RESCHEDULE_"+status,row.time("starts_at")+" → "+starts);
        return bookings.detail(id,actor);
    }

    /** 锁定预约后核对当事人和当前版本，房东一侧还须持有房东角色。 */
    private Row locked(long id,long version,BusinessActor actor) {
        Row row=bookings.locked(id);
        bookings.participant(row,actor);
        if(actor.userId()==row.number("owner_user_id"))actor.require("OWNER");
        bookings.version(row,version);
        return row;
    }

    /** 核查双方能否继续协商。原看房时间必须尚未到达，待付款预约也须在原付款期限内。 */
    private void requireOpen(Row row) {
        if(!Set.of("ACCEPTED","PAID").contains(row.text("status")) || !row.time("starts_at").isAfter(Instant.now()))
            throw conflict("只有看房开始前的已接受或已付款预约可以协商改约");
        if("ACCEPTED".equals(row.text("status")) && bookings.paymentExpired(row))
            throw conflict("原付款期限已过，请重新预约");
    }

    /** 锁定该预约未处理的改约提议，避免双方同时对同一提议作出决定。 */
    private Row pending(long id) {
        return db.one("SELECT * FROM booking_reschedule WHERE booking_id=? AND status='PENDING' FOR UPDATE",id);
    }

    /** 判断拟定的看房时间距当前是否不足十五分钟。 */
    private static boolean tooClose(Instant starts) {
        return starts.isBefore(Instant.now().plus(Duration.ofMinutes(15)));
    }

    /** 过期提议不得继续占用双方界面。下一条有效提议可在预约行锁内替换它。 */
    static boolean canDisplay(Row row,Instant paymentNow) {
        return row.time("starts_at").isAfter(Instant.now()) && !tooClose(row.time("proposed_at"))
                && ("PAID".equals(row.text("status")) || ("ACCEPTED".equals(row.text("status"))
                    && !expired(row.time("payment_deadline"),paymentNow)));
    }

    /** 限制看房时间至少提前十五分钟，且最多可约未来六十天。 */
    static void requireFuture(Instant starts) {
        if(tooClose(starts) || starts.isAfter(Instant.now().plus(Duration.ofDays(60))))
            throw bad("预约时间须在15分钟后至60天内");
    }

    /** 旧时间下签发的到场码不能留到改约后使用。 */
    private void changeTime(long id,Instant starts) {
        db.update("UPDATE booking SET starts_at=?,arrival_code_hash=NULL,code_expires_at=NULL,version=version+1 WHERE id=?",
                Timestamp.from(starts),id);
    }

    /** 在原看房时间不变时递增预约版本，使旧页面上的协商操作失效。 */
    private void advance(long id) {
        db.update("UPDATE booking SET version=version+1 WHERE id=?",id);
    }
}
