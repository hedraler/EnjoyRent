package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.dto.ContractContracts.Contract;
import com.enjoyrent.common.business.*;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.transport.*;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController @RequiredArgsConstructor
public class TradeLetters implements FactHandler {
    private final BusinessStore db;
    private final ObjectMapper json;
    private final DomainOutbox outbox;
    private final BookingService bookings;
    private final LeaseService leases;
    private final ContractService contracts;
    private final DemoPolicy simulation;

    private Row context(String type,long id){
        String from=switch(type){
            case "BOOKING" -> "LEFT JOIN lease_intent i ON FALSE LEFT JOIN lease_contract c ON FALSE LEFT JOIN rent_bill rb ON FALSE WHERE b.id=?";
            case "INTENT" -> "JOIN lease_intent i ON i.booking_id=b.id LEFT JOIN lease_contract c ON c.intent_id=i.id LEFT JOIN rent_bill rb ON FALSE WHERE i.id=?";
            case "CONTRACT" -> "JOIN lease_intent i ON i.booking_id=b.id JOIN lease_contract c ON c.intent_id=i.id LEFT JOIN rent_bill rb ON FALSE WHERE c.id=?";
            case "RENT_BILL" -> "JOIN lease_intent i ON i.booking_id=b.id JOIN lease_contract c ON c.intent_id=i.id JOIN rent_bill rb ON rb.contract_id=c.id WHERE rb.id=?";
            default -> throw missing();
        };
        return db.one((db.postgres() ? """
            SELECT b.id booking_id,b.unit_id,b.tenant_user_id,b.owner_user_id,b.property_snapshot_json,
              (b.property_snapshot_json #>> '{input,title}') home_title,u.username owner_name,
              c.id contract_id,rb.id bill_id,i.id intent_id
            FROM booking b LEFT JOIN trade_party u ON u.id=b.owner_user_id
            """ : """
            SELECT b.id booking_id,b.unit_id,b.tenant_user_id,b.owner_user_id,b.property_snapshot_json,
              b.property_snapshot_json->>'$.input.title' home_title,u.username owner_name,
              c.id contract_id,rb.id bill_id,i.id intent_id
            FROM booking b LEFT JOIN trade_party u ON u.id=b.owner_user_id
            """)+from,id);
    }
    @EventListener
    public void notice(LocalAudit.Recorded event){
        String type=event.type(),action=event.action();
        long id=event.id();
        if(action.startsWith("MQ_"))return;
        var actor=db.one("SELECT actor_user_id FROM operation_event WHERE id=?",event.number()).nullable("actor_user_id");
        if("CASE".equals(type)){
            if("RESOLVE".equals(action)){
                var report=db.one("SELECT reporter_user_id FROM support_case WHERE id=? AND status='CLOSED'",id);
                if(report!=null)send(event,report.number("reporter_user_id"),"TENANT","投诉处理结果已送达",null);
            }
            return;
        }
        if(!Set.of("BOOKING","INTENT","REWARD","CONTRACT","RENT_BILL").contains(type))return;
        Row row=type.equals("REWARD")?db.one("""
            SELECT owner_user_id,creator_user_id,booking_id FROM reward_claim WHERE id=?
            """,id):context(type,id);
        if(row==null)throw missing();
        long owner=row.number("owner_user_id");
        long second=row.number(type.equals("REWARD")?"creator_user_id":"tenant_user_id");
                String title =
                switch (type) {
                    case "BOOKING" -> switch(action) {
                        case "RESCHEDULE" -> "租客已修改看房时间";
                        case "RESCHEDULE_REQUEST" -> "有新的看房改约提议";
                        case "RESCHEDULE_ACCEPTED" -> "看房改约已确认";
                        case "RESCHEDULE_REJECTED" -> "看房改约未通过";
                        case "RESCHEDULE_WITHDRAWN" -> "看房改约提议已撤回";
                        default -> "看房预约有新进度";
                    };
                    case "INTENT" -> "成交意向有新进度";
                    case "REWARD" -> "推广奖励有新进度";
                    case "CONTRACT" -> "合同签约有新进度";
                    case "RENT_BILL" -> "租金账单有新进度";
                    default -> "推广合作有新进度";
                };
        if(!Objects.equals(owner,actor))send(event,owner,"OWNER",title,row);
        if(!Objects.equals(second,actor))send(event,second,type.equals("REWARD")?"CREATOR":"TENANT",title,row);
    }
    private void send(LocalAudit.Recorded event,long user,String audience,String title,Row row){
        outbox.change("NoticeRequested","NOTICE",event.number(),user,
                new NoticeDelivery(user,event.number(),event.type(),event.id(),event.action(),audience,title,
                    row==null?null:row.nullable("booking_id"),row==null?null:row.nullable("contract_id"),
                    row!=null && audience.equals("TENANT")?row.text("home_title"):null));
    }

    public boolean accepts(String producer,String type){return producer.equals("message") && type.equals("NoticeVisible");}
    public void apply(DomainOutbox.Fact event){
        var ack=json.treeToValue(event.payload(),NoticeDelivery.Visible.class);
        if(ack.eventId()!=event.id() || ack.recipient()!=event.version())throw new IllegalArgumentException();
        db.update((db.postgres() ? """
            INSERT INTO notice_seen(audit_id,recipient,notice_id,visible_at) VALUES(?,?,?,?)
            ON CONFLICT(audit_id,recipient) DO NOTHING
            """ : """
            INSERT INTO notice_seen(audit_id,recipient,notice_id,visible_at) VALUES(?,?,?,?)
            ON DUPLICATE KEY UPDATE notice_id=notice_id
            """),ack.eventId(),ack.recipient(),ack.noticeId(),new java.sql.Timestamp(ack.visibleAt()));
    }

    public record Deposit(long id,long bookingId,String kind,long amountFen,String reason,Instant createdAt){}
    @PostMapping("/internal/letters/detail")
    @Transactional(readOnly=true)
    public Letter detail(@RequestBody Display.LetterKey key){
        InternalClient.require("message");
        var identity=Delegation.actor();
        var actor=new BusinessActor(identity.id(),Set.of("ROLE_TENANT"));
        Row row=context(key.type(),key.id());
        if(row==null || row.number("tenant_user_id")!=actor.userId())throw missing();
        row.values().put("subject_type",key.type());
        row.values().put("action",key.action());
        row.values().put("title","业务进度已更新");
        Row audit=key.eventId()==null?null:db.one("""
            SELECT detail FROM operation_event WHERE id=? AND subject_type=? AND subject_id=? AND action=?
            """,key.eventId(),key.type(),key.id(),key.action());
        row.values().put("event_detail",audit==null?null:audit.text("detail"));
        var booking = bookings.detail(row.number("booking_id"), actor);
        Intent intent = key.type().equals("INTENT") ? leases.detail(row.number("intent_id"), actor) : null;
        Long contractId = intent == null ? row.nullable("contract_id") : intent.contractId();
        Contract contract = contractId == null ? null : contracts.detail(contractId, actor);
        var deposits = db.list("SELECT id,booking_id,kind,amount_fen,reason,created_at FROM deposit_transaction WHERE booking_id=? ORDER BY id",
                booking.id()).stream().map(d -> new Deposit(d.number("id"), d.number("booking_id"), d.text("kind"),
                    d.number("amount_fen"), d.text("reason"), d.time("created_at"))).toList();
        String body = wording(row).body();
        String note = row.text("event_detail");
        if (key.type().equals("BOOKING") && ("ACCEPT".equals(row.text("action")) || "CANCEL".equals(row.text("action")))
                && note != null && !note.isBlank()) body += "\n房东留言 · " + note.strip();
        return new Letter( body, home(row), booking, intent, contract, row.nullable("bill_id"),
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
    public record Home(String title, String unit, String city, String district, String community, Long photoId, String owner) {}
    /** 租客来信及其业务上下文，金额使用分，账单编号指向原通知对应的期次。 */
    public record Letter( String body, Home home, Booking booking, Intent intent, Contract contract,
                         Long billId, long depositFen, List<Deposit> deposits, boolean paymentsEnabled) {}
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
