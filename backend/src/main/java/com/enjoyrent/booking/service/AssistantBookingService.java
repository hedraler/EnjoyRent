package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.Create;
import com.enjoyrent.catalog.dto.CatalogContracts.Snapshot;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.service.PromotionService;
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
@Transactional(isolation = Isolation.READ_COMMITTED)
public class AssistantBookingService {
    private final BusinessStore db;
    private final BookingService bookings;
    private final PromotionService promotion;
    private final ObjectMapper json;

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
        verify(selection, actor, promotion.lockUnit(selection.unitId()));
        return window();
    }

    /** 幂等重放交给原服务比较原始时间，不因之后的改约、价格变动或下架而重复下单。 */
    public Receipt confirm(Confirmation input, BusinessActor actor) {
        if (!input.confirmed()) throw bad("请先确认看房申请");
        var selected = input.selection();
        // 与 BookingService.create 使用相同的加锁顺序，等待并发请求提交后再查原号。
        var row = promotion.lockUnit(selected.unitId());
        if (lookup(input.requestId(), actor) == null) {
            if (input.feeFen() != DepositService.AMOUNT_FEN) throw conflict("预约款已变更，请重新核对");
            verify(selected, actor, row);
        }
        var result = bookings.create(new Create(selected.unitId(), selected.startsAt(), input.requestId()), actor);
        if (result.propertyId() != selected.propertyId()) throw conflict("房源已变化，请重新选择");
        return new Receipt(result.id(), input.requestId(), result.propertyId(), result.unitId(),
                result.startsAt(), result.status());
    }

    /** 未查到本人的原号时返回空值，不泄漏其他租客的预约是否存在。 */
    @Transactional(readOnly = true)
    public Receipt lookup(UUID requestId, BusinessActor actor) {
        var row = db.one("""
                SELECT id,property_id,unit_id,starts_at,status FROM booking
                WHERE tenant_user_id=? AND request_id=?
                """, actor.userId(), requestId.toString());
        if (row == null) return null;
        return new Receipt(row.number("id"), requestId, row.number("property_id"), row.number("unit_id"),
                row.time("starts_at"), row.text("status"));
    }

    /** 复用平台房源锁、产权回避、可租状态及看房时间校验，在锁内拒绝过时的确认卡。 */
    private void verify(Selection selected, BusinessActor actor, Row row) {
        bookings.available(row);
        if (promotion.self(row, actor.userId())) throw forbidden();
        var unit = json.readValue(row.text("snapshot_json"), Snapshot.class).units().stream()
                .filter(item -> item.id() == selected.unitId()).findFirst().orElseThrow(() -> conflict("房间已下架"));
        if (selected.monthlyRentFen() != unit.monthlyRentFen()) throw conflict("月租已调整，请重新搜索并核对");
        if (selected.propertyId() != row.number("id") || selected.revision() != row.number("version")) {
            throw conflict("房源版本已变化，请重新搜索并核对");
        }
        BookingRescheduleService.requireFuture(selected.startsAt());
        if (db.count("""
                SELECT COUNT(*) FROM booking WHERE tenant_user_id=? AND unit_id=?
                  AND status IN ('REQUESTED','ACCEPTED','PAID','REVIEW')
                """, actor.userId(), selected.unitId()) > 0) throw conflict("该房间已有预约，请到我的订单查看");
        if (db.count("""
                SELECT COUNT(*) FROM booking WHERE tenant_user_id=? AND starts_at=?
                  AND status IN ('REQUESTED','ACCEPTED','PAID')
                """, actor.userId(), java.sql.Timestamp.from(selected.startsAt())) > 0) {
            throw conflict("这个时间你已有看房安排，请换一个时间");
        }
    }
}
