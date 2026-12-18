package com.enjoyrent.support.notice;

import com.enjoyrent.booking.dto.BookingContracts.Booking;
import com.enjoyrent.booking.dto.BookingContracts.Intent;
import com.enjoyrent.booking.dto.ContractContracts.Contract;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.SupportContracts.Deposit;
import com.enjoyrent.wallet.service.WalletSimulationPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import static com.enjoyrent.common.business.BusinessRules.missing;

/** 用户端业务收件箱。按该笔交易的参与关系划分接收身份，原通知文案与实时业务记录分别返回。 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class BusinessNoticeService {
    private final BusinessStore db;
    private final BookingService bookings;
    private final LeaseService leases;
    private final ContractService contracts;
    private final WalletSimulationPolicy simulation;
    private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Value("${app.phase4.enabled:false}")
    private boolean snapshots;
    private static final String SNAPSHOT_FROM = " FROM business_notice_entry n WHERE n.user_id=? ";
    private static final String SNAPSHOT_COLUMNS = "SELECT n.notice_id id,n.subject_type,n.subject_id,n.created_at,n.read_at,n.display_title,n.display_intro,n.audience";

    /** 两行通知单元。工作台提醒省略交易类型、房源和业务编号。 */
    public record Notice(long id, String title, String intro, String kind, String workspace, Instant createdAt,
                         Instant readAt, @com.fasterxml.jackson.annotation.JsonInclude(
                                 com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Long caseId) {
        /** 创建不关联工单的普通通知或工作台提醒，省略工单编号。 */
        public Notice(long id,String title,String intro,String kind,String workspace,Instant createdAt,Instant readAt) {
            this(id,title,intro,kind,workspace,createdAt,readAt,null);
        }
    }
    /** 当前筛选的分页结果及完整收件箱的未读总数。 */
    public record Inbox(List<Notice> items, int page, int size, long total, long unreadTotal) {}
    /** 工作台通知保留原业务引用，用于房东打开对应报价、预约或合同。 */
    public record OwnerNotice(long id, String title, String kind, long recordId, Long bookingId,
                              Long contractId, String action, Instant createdAt, Instant readAt) {}
    /** 房东在该笔交易中实际收到的通知及其未读总数。 */
    public record OwnerInbox(PageResult<OwnerNotice> notices, long unreadTotal) {}
    /** 来自预约时房源快照的展示资料与接待方账号。 */
    public record Home(String title, String unit, String city, String district, String community, Long photoId, String owner) {}
    /** 租客来信及其业务上下文，金额使用分，账单编号指向原通知对应的期次。 */
    public record Letter(Notice notice, String body, Home home, Booking booking, Intent intent, Contract contract,
                         Long billId, long depositFen, List<Deposit> deposits, boolean paymentsEnabled) {}

    // 所有查询共用接收者和参与者条件，保证分页、未读总数、单条详情采用同一范围。
    private static final String LINKS = """
         FROM notification n
         LEFT JOIN rent_bill rb ON n.subject_type='RENT_BILL' AND rb.id=n.subject_id
         LEFT JOIN lease_contract c ON c.id=CASE WHEN n.subject_type='CONTRACT' THEN n.subject_id ELSE rb.contract_id END
         LEFT JOIN lease_intent i ON i.id=CASE WHEN n.subject_type='INTENT' THEN n.subject_id ELSE c.intent_id END
         LEFT JOIN booking b ON b.id=CASE WHEN n.subject_type='BOOKING' THEN n.subject_id ELSE i.booking_id END
         LEFT JOIN cooperation co ON n.subject_type='COOPERATION' AND co.id=n.subject_id
         LEFT JOIN reward_claim rw ON n.subject_type='REWARD' AND rw.id=n.subject_id
         LEFT JOIN support_case sc ON n.subject_type='CASE' AND sc.id=n.subject_id
                AND sc.reporter_user_id=n.user_id AND sc.status='CLOSED'
        """;
    private static final String SCOPE = """
         WHERE n.user_id=? AND (n.user_id IN (b.tenant_user_id,b.owner_user_id)
            OR n.user_id IN (co.owner_user_id,co.creator_user_id) OR n.user_id IN (rw.owner_user_id,rw.creator_user_id)
            OR sc.id IS NOT NULL)
        """;
    private static final String COLUMNS = """
        SELECT n.id,n.title,n.subject_type,n.subject_id,n.created_at,n.read_at,e.action,
            CASE WHEN sc.id IS NOT NULL OR n.user_id=b.tenant_user_id THEN 'TENANT'
                 WHEN n.user_id IN (co.creator_user_id,rw.creator_user_id) THEN 'CREATOR'
                 ELSE 'OWNER' END AS audience,
            CASE WHEN n.user_id=b.tenant_user_id THEN JSON_UNQUOTE(JSON_EXTRACT(b.property_snapshot_json,'$.input.title')) END AS home_title
        """;
    private static final String EVENT = """
         LEFT JOIN operation_event e ON e.id=n.event_id AND e.subject_type=n.subject_type AND e.subject_id=n.subject_id
        """;

    /** 使用收件箱的参与人条件计算全站通知角标中的业务部分。 */
    public static long countUnread(BusinessStore db, long userId, boolean snapshots) {
        return db.count("SELECT COUNT(*)" + (snapshots ? SNAPSHOT_FROM : LINKS + SCOPE) + " AND n.read_at IS NULL", userId);
    }

    /** 仅在独立房东工作台披露记录编号，同一账号的创作者及租客来信不进入该收件箱。 */
    public OwnerInbox ownerInbox(BusinessActor actor, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        String scope = " WHERE n.user_id=? AND n.user_id IN (b.owner_user_id,co.owner_user_id,rw.owner_user_id)";
        String from = snapshots ? SNAPSHOT_FROM+" AND n.audience='OWNER'" : LINKS+scope;
        var counts = db.one("SELECT COUNT(*) total,COUNT(CASE WHEN n.read_at IS NULL THEN 1 END) unread_total" + from, actor.userId());
        String select = snapshots ? "SELECT n.notice_id id,n.title,n.subject_type,n.subject_id,n.created_at,n.read_at,n.action,n.booking_id,n.contract_id"+from : """
                SELECT n.id,n.title,n.subject_type,n.subject_id,n.created_at,n.read_at,e.action,
                       COALESCE(b.id,rw.booking_id) booking_id,c.id contract_id
                """ + LINKS + EVENT + scope;
        var rows = db.list(select + pageOrder(),
                actor.userId(), size, (page - 1) * size).stream().map(r -> new OwnerNotice(r.number("id"),r.text("title"),
                    r.text("subject_type"),r.number("subject_id"),r.nullable("booking_id"),r.nullable("contract_id"),
                    r.text("action"),r.time("created_at"),r.time("read_at"))).toList();
        return new OwnerInbox(new PageResult<>(rows, page, size, counts.number("total")), counts.number("unread_total"));
    }

    /** 在同一事务快照内读取业务列表和计数，旧通知可由其关联记录识别接收身份。 */
    public Inbox inbox(BusinessActor actor, int page, int size, boolean onlyUnread) {
        PageResult.validate(page, size);
        var counts = db.one("SELECT COUNT(*) total,COUNT(CASE WHEN n.read_at IS NULL THEN 1 END) unread_total" + (snapshots ? SNAPSHOT_FROM : LINKS+SCOPE), actor.userId());
        long unread = counts.number("unread_total");
        String filter = onlyUnread ? " AND n.read_at IS NULL" : "";
        String select=snapshots ? SNAPSHOT_COLUMNS+SNAPSHOT_FROM
                : COLUMNS+LINKS+EVENT+SCOPE;
        var items = db.list(select + filter + pageOrder(),
                actor.userId(), size, (page - 1) * size).stream().map(r->snapshots ? snapshot(r) : summary(r)).toList();
        return new Inbox(items, page, size, onlyUnread ? unread : counts.number("total"), unread);
    }

    /** 只对原通知接收者且为该笔交易租客的账号提供详情。 */
    public Letter detail(long id, BusinessActor actor) {
        var row = db.one(COLUMNS + """
            , b.id booking_id,b.property_snapshot_json,b.unit_id,u.username owner_name,e.detail event_detail,
              c.id contract_id,i.id intent_id,rb.id bill_id
            """ + LINKS + EVENT + " LEFT JOIN app_user u ON u.id=b.owner_user_id " + SCOPE
                + " AND n.id=? AND n.user_id=b.tenant_user_id", actor.userId(), id);
        if (row == null) throw missing();
        var notice = snapshots ? snapshot(db.one(SNAPSHOT_COLUMNS+SNAPSHOT_FROM+" AND n.notice_id=? AND n.audience='TENANT'",actor.userId(),id)) : summary(row);
        var booking = bookings.detail(row.number("booking_id"), actor);
        Intent intent = notice.kind().equals("INTENT") ? leases.detail(row.number("intent_id"), actor) : null;
        Long contractId = intent == null ? row.nullable("contract_id") : intent.contractId();
        Contract contract = contractId == null ? null : contracts.detail(contractId, actor);
        var deposits = db.list("SELECT id,booking_id,kind,amount_fen,reason,created_at FROM deposit_transaction WHERE booking_id=? ORDER BY id",
                booking.id()).stream().map(d -> new Deposit(d.number("id"), d.number("booking_id"), d.text("kind"),
                    d.number("amount_fen"), d.text("reason"), d.time("created_at"))).toList();
        String body = wording(row).body();
        String note = row.text("event_detail");
        if (notice.kind().equals("BOOKING") && ("ACCEPT".equals(row.text("action")) || "CANCEL".equals(row.text("action")))
                && note != null && !note.isBlank()) body += "\n房东留言 · " + note.strip();
        return new Letter(notice, body, home(row), booking, intent, contract, row.nullable("bill_id"),
                DepositService.AMOUNT_FEN, deposits, simulation.enabled());
    }

    /** 从预约快照提取展示信息，跳过产权材料与私有地址。 */
    private Home home(Row row) {
        var snapshot = json.readTree(row.text("property_snapshot_json"));
        var input = snapshot.path("input");
        String unit = "出租单元 #" + row.number("unit_id");
        for (var entry : snapshot.path("units")) {
            if (entry.path("id").asLong() == row.number("unit_id")) {
                unit = entry.path("name").asText(unit);
                break;
            }
        }
        var photos = input.path("photoFileIds");
        Long photo = photos.isEmpty() ? null : photos.get(0).asLong();
        return new Home(row.text("home_title"), unit, input.path("city").asText(""), input.path("district").asText(""),
                input.path("community").asText(""), photo, row.text("owner_name"));
    }

    /** 按创建时间和原通知编号倒序分页，快照表和原通知表沿用同一排列规则。 */
    private String pageOrder() {
        return " ORDER BY n.created_at DESC,"+(snapshots ? "n.notice_id" : "n.id")+" DESC LIMIT ? OFFSET ?";
    }

    /** 将收件箱快照转换为通知摘要。工单保留本人查看入口，房东与创作者收到前往对应工作台的提示。 */
    private Notice snapshot(Row row) {
        if (row==null) throw missing();
        if ("CASE".equals(row.text("subject_type"))) return caseNotice(row);
        String workspace=switch(row.text("audience")) {
            case "OWNER","OWNER_HINT" -> "房东工作台";
            case "CREATOR" -> "创作者工作台";
            default -> null;
        };
        return new Notice(row.number("id"),row.text("display_title"),row.text("display_intro"),
                workspace==null?row.text("subject_type"):"WORKSPACE",workspace,row.time("created_at"),row.time("read_at"));
    }

    /** 只携带工单编号，具体内容由本人专用接口复核提交人后读取。 */
    private Notice caseNotice(Row row) {
        return new Notice(row.number("id"),"举报与申诉已有处理结论","查看处理结果和原提交记录",
                "CASE",null,row.time("created_at"),row.time("read_at"),row.number("subject_id"));
    }

    /** 按业务参与身份生成旧版列表文案。 */
    private Notice summary(Row row) {
        if ("CASE".equals(row.text("subject_type"))) return caseNotice(row);
        String audience = row.text("audience");
        String workspace = switch (audience) { case "OWNER" -> "房东工作台"; case "CREATOR" -> "创作者工作台"; default -> null; };
        if (workspace != null) {
            return new Notice(row.number("id"), "来自【" + workspace + "】的业务消息提示", "请前往【" + workspace + "】进行查看",
                    "WORKSPACE", workspace, row.time("created_at"), row.time("read_at"));
        }
        var copy = wording(row);
        String home = row.text("home_title");
        String intro = home == null || home.isBlank() ? "您有一条" + copy.subject() : "您有来自【" + home + "】的" + copy.subject();
        return new Notice(row.number("id"), copy.title(), intro, row.text("subject_type"), null, row.time("created_at"), row.time("read_at"));
    }

    /** 对应事件发生时的标题、简介主题和正文。 */
    private record Copy(String title, String subject, String body) {}
    /** 用不可变的原事件描述来信，没有事件关联的旧通知沿用原始标题。 */
    private Copy wording(Row row) {
        String kind = row.text("subject_type");
        String event = kind + "/" + row.text("action");
        return switch (event) {
            case "BOOKING/RESCHEDULE_REQUEST" -> new Copy("有新的看房改约提议","改约提议","请打开预约确认或拒绝提议。双方同意前仍按原时间看房，原付款期限不变。");
            case "BOOKING/RESCHEDULE_ACCEPTED" -> new Copy("看房改约已确认","改约结果","双方已同意新时间，请按预约记录中的时间看房。原付款期限不变。");
            case "BOOKING/RESCHEDULE_REJECTED" -> new Copy("看房改约未通过","改约结果","原看房时间和付款安排保持不变。");
            case "BOOKING/RESCHEDULE_WITHDRAWN" -> new Copy("看房改约提议已撤回","改约结果","原看房时间和付款安排保持不变。");
            case "BOOKING/ACCEPT" -> new Copy("看房预约已确认", "预约成功提示", "房东已确认您的看房时间。请在确认后的 15 分钟内支付预约款，以保留本次看房安排。");
            case "BOOKING/PAYMENT_TIMEOUT" -> new Copy("看房预约已超时关闭", "预约关闭提示", "本次预约在付款截止前未收到预约款，现已关闭。");
            case "BOOKING/CANCEL" -> new Copy("看房预约已取消", "预约取消提示", "本次看房预约已取消。预约款的支付及退款情况可在预约记录中核对。");
            case "BOOKING/VERIFY_ARRIVAL" -> new Copy("看房到场已核验", "到场确认消息", "房东已核验本次到场码，您的到场情况已记录。");
            case "CONTRACT/INVITE" -> new Copy("收到租赁合同签署邀请", "合同签署邀请", "房东已签署合同并向您发出邀请。请在邀请截止前阅读合同、签署并支付首期租金，符合条件的预约款可抵扣首期租金。");
            case "CONTRACT/ACTIVATE" -> new Copy("租赁成交已确认", "成交消息", "双方已签署合同，首期租金已支付，租赁合同现已生效。后续租金按合同约定的账期缴纳。");
            case "INTENT/APPROVE" -> new Copy("租赁成交已确认", "成交消息", "平台已审核成交凭证并确认本次租赁。您可以查看这笔成交意向的处理记录。");
            case "CONTRACT/END_DUE" -> new Copy("合同租期已结束", "租期结束提醒", "约定租期已结束，合同和各期账单仍可查看。");
            case "RENT_BILL/DUE" -> new Copy("本期租金已到付款日", "租金缴纳提醒", "本期租金已到约定付款日，请核对账期和应付金额后完成支付。");
            case "INTENT/CREATE" -> new Copy("收到租赁成交意向", "成交意向提示", "房东已发起本次租赁意向，您可以查看签约进度。");
            case "INTENT/CANCEL" -> new Copy("租赁意向已取消", "意向取消提示", "本次租赁意向已取消，原业务记录仍可查看。");
            default -> {
                String subject = switch (kind) { case "BOOKING" -> "预约进度提醒"; case "RENT_BILL" -> "账单进度提醒";
                    case "CONTRACT" -> "合同进度提醒"; default -> "成交意向提醒"; };
                yield new Copy(row.text("title"), subject, row.text("title") + "。您可以查看关联记录，核对这笔业务的最新进度。");
            }
        };
    }
}
