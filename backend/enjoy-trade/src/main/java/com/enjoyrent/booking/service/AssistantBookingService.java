package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.Create;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.TradeFacts;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.enjoyrent.common.business.BusinessRules.*;

/**
 * 对话预约与订单页共用 BookingService。预览没有业务写入，最终核对与下单在同一房源锁下完成。
 * 请求号只在当前登录租客范围内查询，不向助手返回门牌、产权、推广及其他参与者资料。
 */
@Service
@RequiredArgsConstructor
public class AssistantBookingService {
    private final BusinessStore db;
    private final BookingService bookings;
    private final TradeDirectory directory;

    /** 约看时间由租客提出，显示平台允许的申请范围，不表示房东已承诺接待。 */
    public record Window(Instant earliest, Instant latest, long feeFen, String feeNote) {}

    /** 绑定选中单元、当前版本、展示月租和本人期望的时间。 */
    public record Selection(@Positive long propertyId, @Positive long unitId, @PositiveOrZero long revision,
                            @Positive long monthlyRentFen, @NotNull Instant startsAt) {}

    /** 必须明确确认预览金额和条件。请求号贯穿原号查单、首次提交及重试。 */
    public record Confirmation(@NotNull @Valid Selection selection, @NotNull UUID requestId,
                               @Positive long feeFen, @AssertTrue boolean confirmed) {}

    /** 本人可核对的最小订单回执，状态始终从业务库获取。 */
    public record Receipt(long id, UUID requestId, long propertyId, long unitId, Instant startsAt, String status) {}

    /** 平台允许申请的时间范围以及预约款支付节点。 */
    public Window window() {
        Instant now = Instant.now();
        return new Window(now.plus(Duration.ofMinutes(15)), now.plus(Duration.ofDays(60)),
                DepositService.AMOUNT_FEN, "提交时不扣款。房东接受后，请在 15 分钟内前往订单支付预约款。");
    }

    /** 只核对原房源和申请资格，不创建预约、资金记录、消息或推广事件。 */
    public Window preview(Selection selection, BusinessActor actor) {
        actor.require("TENANT");
        var home=directory.unit(selection.unitId());
        if(directory.related(home,actor.userId()))throw forbidden();
        bookings.checkSelection(request(selection,UUID.randomUUID()),home);
        bookings.requireFree(selection.unitId(),actor,selection.startsAt(),true);
        return window();
    }

    /** 幂等重放交给原服务比较原始时间，不因之后的改约、价格变动或下架而重复下单。 */
    public Receipt confirm(Confirmation input, BusinessActor actor) {
        actor.require("TENANT");
        if (!input.confirmed()) throw bad("请先确认看房申请");
        var selected = input.selection();
        // 与 BookingService.create 使用相同的加锁顺序，等待并发请求提交后再查原号。
        if(lookup(input.requestId(),actor)==null && input.feeFen()!=DepositService.AMOUNT_FEN)
            throw conflict("预约款已变更，请重新核对");
        com.enjoyrent.booking.dto.BookingContracts.Booking result;
        try {
            result=bookings.createChecked(request(selected,input.requestId()),actor,true);
        } catch (TradeReservations.InProgress busy) {
            // The read-only operation endpoint reconciles this UUID. A terminal 409 would close its card.
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"原申请核对中，请按原编号查询");
        }
        if (result.propertyId() != selected.propertyId()) throw conflict("房源已变化，请重新选择");
        return new Receipt(result.id(), input.requestId(), result.propertyId(), result.unitId(),
                result.startsAt(), result.status());
    }

    /** 未查到本人的原号时返回空值，不泄漏其他租客的预约是否存在。 */
    @Transactional(readOnly = true)
    public Receipt lookup(UUID requestId, BusinessActor actor) {
        actor.require("TENANT");
        var row = db.one("""
                SELECT id,property_id,unit_id,starts_at,status FROM booking
                WHERE tenant_user_id=? AND request_id=?
                """, actor.userId(), requestId.toString());
        if (row == null) return null;
        return new Receipt(row.number("id"), requestId, row.number("property_id"), row.number("unit_id"),
                row.time("starts_at"), row.text("status"));
    }

    /** 复用平台房源锁、产权回避、可租状态及看房时间校验，在锁内拒绝过时的确认卡。 */
    private Create request(Selection q,UUID uuid){
        return new Create(q.unitId(),q.startsAt(),uuid,q.propertyId(),q.revision(),q.monthlyRentFen());
    }
}
