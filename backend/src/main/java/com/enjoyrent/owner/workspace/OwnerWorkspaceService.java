package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Cooperation;
import com.enjoyrent.promotion.service.CooperationService;
import com.enjoyrent.wallet.dto.WalletContracts.Summary;
import com.enjoyrent.wallet.service.WalletQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.*;
import java.util.List;
import java.util.Set;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 房东工作台的只读查询。所有查询同时限制当前账号与该笔业务的房东身份，预约使用创建时的房源快照。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class OwnerWorkspaceService {
    private final BusinessStore db;
    private final ObjectMapper json;
    private final CooperationService cooperations;
    private final WalletQueryService wallet;
    @org.springframework.beans.factory.annotation.Value("${app.phase4.enabled:false}")
    private boolean projected;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String VISIT_FROM = """
            FROM booking b JOIN app_user a ON a.id=b.tenant_user_id
            LEFT JOIN user_profile u ON u.user_id=a.id
            """;
    private static final String VISITS = VISIT_FROM+" WHERE b.owner_user_id=? ";
    private static final String VISIT_FIELDS = """
            SELECT b.id,b.unit_id,b.property_id,b.starts_at,b.status,b.version,b.payment_deadline,
                   b.property_snapshot_json snapshot,COALESCE(NULLIF(u.display_name,''),a.username) tenant,
                   JSON_EXTRACT(b.source_json,'$.arrivalFen') arrival_fen
            """;
    private static final String OFFERS = """
            FROM cooperation c JOIN rental_unit u ON u.id=c.unit_id
            JOIN rental_property p ON p.id=u.property_id AND p.owner_user_id=c.owner_user_id
            JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            JOIN app_user a ON a.id=c.creator_user_id LEFT JOIN creator_profile cp ON cp.user_id=a.id
            WHERE c.owner_user_id=?
            """;
    private static final String OFFER_FIELDS = """
            SELECT c.id,c.unit_id,c.created_at,p.id property_id,r.snapshot_json snapshot,
                   COALESCE(NULLIF(cp.display_name,''),a.username) creator
            """;
    private static final String EFFECTIVE = """
             CASE WHEN c.status IN ('PENDING','ACTIVE') AND c.expires_at<=UTC_TIMESTAMP(3)
                  THEN 'EXPIRED' ELSE c.status END
            """;

    /** 房源摘要。未选择具体房间时租金为当前对象中的最低报价，私有证明材料不进入工作台摘要。 */
    public record Home(long propertyId, Long unitId, String title, String unit, String city, String district,
                       String address, String mode, BigDecimal area, Long rentFen, int units, Long photoId) {}
    /** 接待记录及接受该笔预约需要预留的到场奖励；没有推广来源时为零。 */
    public record Visit(long id, Home home, String tenant, Instant startsAt, String status, long version,
                        Instant paymentDeadline, long arrivalFen) {}
    /** 创作者的原始报价、服务端分别计算的费用及所申请的出租对象。 */
    public record Offer(Cooperation quote, Home home, String creator, Instant createdAt) {}
    /** 以服务端上海日期为基准的工作台总览，待办总数来自全量筛选。 */
    public record Overview(LocalDate today, Visit nextVisit, PageResult<Visit> schedule, long pendingVisits,
                           Visit firstRequest, long pendingOffers, Offer firstOffer, List<Home> homes, Summary budget, Bills bills) {}
    public record Bills(long pendingCount,long pendingFen) {}

    /** 读取下一场已付款接待、选中日期的日程、待办摘要、近期房源和本人钱包。 */
    public Overview overview(BusinessActor actor, int day, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        if (day != 0 && day != 1) throw bad("日期范围须为今天或明天");
        Instant now = Instant.now();
        LocalDate today = now.atZone(ZONE).toLocalDate();
        LocalDate date = today.plusDays(day);
        String range = " AND b.starts_at>=? AND b.starts_at<? AND b.status IN ('REQUESTED','ACCEPTED','PAID','ARRIVED','REVIEW')";
        Timestamp from = Timestamp.from(date.atStartOfDay(ZONE).toInstant());
        Timestamp to = Timestamp.from(date.plusDays(1).atStartOfDay(ZONE).toInstant());
        long user = actor.userId();
        long total = db.count("SELECT COUNT(*) FROM booking b WHERE b.owner_user_id=?" + range, user, from, to);
        var schedule = db.list(VISIT_FIELDS + VISITS + range + " ORDER BY b.starts_at,b.id LIMIT ? OFFSET ?",
                user, from, to, size, (page - 1) * size).stream().map(this::visit).toList();
        var next = db.one(VISIT_FIELDS + VISITS + " AND b.status='PAID' AND b.starts_at>=? ORDER BY b.starts_at,b.id LIMIT 1",
                user, Timestamp.from(now));
        var requests = projected ? projectedRequests(user) : requests(actor, 1, 1);
        var quotes = offers(actor, "PENDING", 1, 1);
        var homes = db.list("""
                SELECT p.id property_id,r.snapshot_json snapshot FROM rental_property p JOIN property_revision r
                  ON r.property_id=p.id AND r.revision_number=p.revision_number
                WHERE p.owner_user_id=? ORDER BY p.updated_at DESC,p.id DESC LIMIT 3
                """, user).stream().map(row -> home(row, null)).toList();
        return new Overview(today, next == null ? null : visit(next), new PageResult<>(schedule, page, size, total),
                requests.total(), requests.items().stream().findFirst().orElse(null), quotes.total(),
                quotes.items().stream().findFirst().orElse(null), homes, wallet.summary(actor),projected ? bills(user) : null);
    }

    private PageResult<Visit> projectedRequests(long owner) {
        String scope=" AND b.status='REQUESTED' AND s.status='REQUESTED' AND s.owner_user_id=?";
        String join=" JOIN owner_booking_summary s ON s.booking_id=b.id";
        long total=db.count("SELECT COUNT(*) FROM booking b"+join+" WHERE b.owner_user_id=s.owner_user_id"+scope,owner);
        var rows=db.list(VISIT_FIELDS+VISIT_FROM+join+" WHERE b.owner_user_id=s.owner_user_id"+scope+" ORDER BY b.starts_at,b.id LIMIT 1",owner);
        return new PageResult<>(rows.stream().map(this::visit).toList(),1,1,total);
    }

    private Bills bills(long owner) {
        var row=db.one("SELECT COALESCE(SUM(pending_bills),0) total,COALESCE(SUM(pending_fen),0) amount FROM owner_contract_summary WHERE owner_user_id=?",owner);
        return new Bills(row.number("total"),row.number("amount"));
    }

    /** 按接待时间列出全部待处理请求，允许房东查看已错过接受时间的记录并处理取消。 */
    public PageResult<Visit> requests(BusinessActor actor, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        String where = " AND b.status='REQUESTED'";
        long total = db.count("SELECT COUNT(*) FROM booking b WHERE b.owner_user_id=?" + where, actor.userId());
        var rows = db.list(VISIT_FIELDS + VISITS + where + " ORDER BY b.starts_at,b.id LIMIT ? OFFSET ?",
                actor.userId(), size, (page - 1) * size);
        return new PageResult<>(rows.stream().map(this::visit).toList(), page, size, total);
    }

    /** 按当前账号读取准确的一笔预约，兼具其他角色也不能打开他人接待记录。 */
    public Visit visit(BusinessActor actor, long id) {
        actor.require("OWNER");
        Row row = db.one(VISIT_FIELDS + VISITS + " AND b.id=?", actor.userId(), id);
        if (row == null) throw missing();
        return visit(row);
    }

    /** 按有效状态筛选后分页，已到期的待审申请从待办移出。 */
    public PageResult<Offer> offers(BusinessActor actor, String status, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        if (!Set.of("all","PENDING","ACTIVE","REJECTED","EXPIRED","REVOKED").contains(status)) throw bad("合作状态不合法");
        String where = OFFERS + " AND (?='all' OR " + EFFECTIVE + "=?)";
        long total = db.count("SELECT COUNT(*) " + where, actor.userId(), status, status);
        var rows = db.list(OFFER_FIELDS + where + " ORDER BY c.id DESC LIMIT ? OFFSET ?", actor.userId(), status, status, size, (page-1)*size);
        return new PageResult<>(rows.stream().map(r -> offer(r, actor)).toList(), page, size, total);
    }

    /** 读取一个属于当前房东的合作及其最新授权状态。 */
    public Offer offer(BusinessActor actor, long id) {
        actor.require("OWNER");
        Row row = db.one(OFFER_FIELDS + OFFERS + " AND c.id=?", actor.userId(), id);
        if (row == null) throw missing();
        return offer(row, actor);
    }

    /** 复用正式报价规则与费用快照，不在工作台另算金额。 */
    private Offer offer(Row row, BusinessActor actor) {
        return new Offer(cooperations.ownerQuote(row.number("id"), actor), home(row, row.number("unit_id")),
                row.text("creator"), row.time("created_at"));
    }

    /** 从已过滤的接待记录构建视图，不返回核验码及其摘要。 */
    private Visit visit(Row row) {
        String amount = row.text("arrival_fen");
        return new Visit(row.number("id"), home(row, row.number("unit_id")), row.text("tenant"), row.time("starts_at"),
                row.text("status"), row.number("version"), row.time("payment_deadline"), amount == null ? 0 : Long.parseLong(amount));
    }

    /** 兼容缺图、缺省份与已从现行版本移除的房间，使用稳定编号定位具体出租对象。 */
    private Home home(Row row, Long unitId) {
        var snapshot = json.readTree(row.text("snapshot"));
        var input = snapshot.path("input");
        var units = snapshot.path("units");
        Long rent = null;
        BigDecimal area = null;
        String unitName = unitId == null ? "" : "出租对象 #" + unitId;
        for (var unit : units) {
            if (unitId != null && unit.path("id").asLong() != unitId) continue;
            if (unit.path("monthlyRentFen").isNumber()) {
                long value = unit.path("monthlyRentFen").asLong();
                rent = rent == null ? value : Math.min(value, rent);
            }
            if (unitId != null || units.size() == 1) {
                unitName = unit.path("name").asText(unitName);
                if (unit.path("area").isNumber()) area = unit.path("area").decimalValue();
            }
        }
        var photo = input.path("photoFileIds").path(0);
        return new Home(row.number("property_id"), unitId, input.path("title").asText("房源 #" + row.number("property_id")),
                unitName, input.path("city").asText(""), input.path("district").asText(""), input.path("address").asText(""),
                input.path("rentalMode").asText(""), area, rent, units.size(), photo.isIntegralNumber() && photo.asLong() > 0 ? photo.asLong() : null);
    }
}
