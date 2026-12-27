package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.Action;
import com.enjoyrent.booking.dto.OrderHome;
import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.ReviewQueue;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.TradeFacts;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 平台模板合同业务，固定房源与条款、记录登录账号签署并生成完整分期账单。线上成交由首期租金支付驱动，不能覆盖已提交的线下凭证。 */
@Service @RequiredArgsConstructor @Transactional(isolation=Isolation.READ_COMMITTED)
public class ContractService {
    public static final ZoneId RENT_ZONE=ZoneId.of("Asia/Shanghai");
    private static final String CONTRACT_VIEW = """
            SELECT c.*,i.booking_id,b.property_snapshot_json,bp.status AS deposit_status FROM lease_contract c
            JOIN lease_intent i ON i.id=c.intent_id JOIN booking b ON b.id=i.booking_id
            LEFT JOIN booking_payment bp ON bp.booking_id=i.booking_id
            """;
    private final BusinessStore db;
    private final BookingService bookings;
    private final LeaseService leases;
    private final TradeFacts promotion;
    private final ObjectMapper json;
    private final TradeDirectory directory;
    private final TradeReservations coordination;

    /** 房东为已有效到场的预约发送固定合同，重复相同条款返回原邀请。 */
    @Transactional(propagation=Propagation.NEVER)
    public Contract invite(long bookingId,Invite input,BusinessActor actor){
        if(input.startDate()==null || input.termMonths()<1 || input.termMonths()>36 || input.monthlyRentFen()<1 || input.monthlyRentFen()>100000000 || !List.of(1,3,6,12).contains(input.paymentCycleMonths()) || input.startDate().isBefore(LocalDate.now(RENT_ZONE)))throw bad("请填写有效起租日、1至36个月租期、合法租金及1、3、6或12个月付款周期");
        return leases.withIntent(bookingId,new Action(input.version(),"房东发起平台合同签约邀请"),actor,
                intent->inviteLocal(input,actor,intent));
    }
    private Contract inviteLocal(Invite input,BusinessActor actor,com.enjoyrent.booking.dto.BookingContracts.Intent intent){
        Row prior=db.one("SELECT id FROM lease_contract WHERE intent_id=?",intent.id());
        if(prior!=null){Contract existing=detail(prior.number("id"),actor);if(existing.startDate().equals(input.startDate()) && existing.termMonths()==input.termMonths() && existing.paymentCycleMonths()==input.paymentCycleMonths() && existing.monthlyRentFen()==input.monthlyRentFen())return existing;throw conflict("已发送的合同不能修改，请取消后重新发送");}
        if(!intent.status().equals("DRAFT"))throw conflict("当前租赁流程不能发送新合同");
        if (expired(intent.deadline(), Instant.now())) throw conflict("意向已到期，请刷新预约后重新发起");
        if (intent.ownerConfirmed() || intent.tenantConfirmed()) {
            throw conflict("已有一方提交线下签约凭证，请继续线下流程或经双方协商取消后重新发起");
        }
        Row booking=bookings.locked(intent.bookingId());
        Row payment=db.one("SELECT status FROM booking_payment WHERE booking_id=?",intent.bookingId());
        long firstAmount=Math.multiplyExact(input.monthlyRentFen(),Math.min(input.termMonths(),input.paymentCycleMonths()));
        if(payment!=null && payment.text("status").equals("PAID") && firstAmount<DepositService.AMOUNT_FEN)throw bad("首期租金需至少50元，才能抵扣未退款预约款");
        Row owner=db.one("SELECT username FROM trade_party WHERE id=?",intent.ownerUserId());
        Row tenant=db.one("SELECT username FROM trade_party WHERE id=?",intent.tenantUserId());
        var snapshot=json.readTree(booking.text("property_snapshot_json")).path("input");
        LocalDate end=input.startDate().plusMonths(input.termMonths());
        String body=String.join("\n","享租客租赁合同（平台模板）","出租方账号："+owner.text("username"),"承租方账号："+tenant.text("username"),
            "房源："+snapshot.path("title").asString(),"地址："+snapshot.path("address").asString(),"出租单元编号："+intent.unitId(),
            "租赁期间："+input.startDate()+" 至 "+end.minusDays(1)+"（含）","租期："+input.termMonths()+"个月",
            "月租金："+java.math.BigDecimal.valueOf(input.monthlyRentFen(),2).toPlainString()+"元","付款周期：每"+input.paymentCycleMonths()+"个月一期，最后一期按剩余完整月份计费。",
            "房东发送邀请时确认以上条款；租客查看并点击签署，签名取当前登录用户名。",
            "请在邀请截止前签署并支付首期租金。未退款的50元预约款抵扣首期租金，已退款则不抵扣。",
            "后续各期账单按合同自动生成，由租客主动支付，不自动扣款。当前租金付款为模拟支付。",
            "已发送合同的内容固定保存。取消、争议及提前解约按平台流程处理，付款记录保留。" );
        Instant now=Instant.now();
        long id=db.insert("INSERT INTO lease_contract(intent_id,unit_id,owner_user_id,tenant_user_id,owner_username,tenant_username,monthly_rent_fen,start_date,end_date,term_months,payment_cycle_months,body_text,body_sha256,deadline,owner_signed_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            intent.id(),intent.unitId(),intent.ownerUserId(),intent.tenantUserId(),owner.text("username"),tenant.text("username"),input.monthlyRentFen(),java.sql.Date.valueOf(input.startDate()),java.sql.Date.valueOf(end),input.termMonths(),input.paymentCycleMonths(),body,hash(body),Timestamp.from(intent.deadline()),Timestamp.from(now));
        for(int month=0,period=1;month<input.termMonths();month+=input.paymentCycleMonths(),period++){
            LocalDate start=input.startDate().plusMonths(month),stop=input.startDate().plusMonths(Math.min(month+input.paymentCycleMonths(),input.termMonths()));
            Instant due=period==1?intent.deadline():start.atStartOfDay(RENT_ZONE).toInstant();
            long amount=Math.multiplyExact(input.monthlyRentFen(),Math.min(input.paymentCycleMonths(),input.termMonths()-month));
            db.update("INSERT INTO rent_bill(contract_id,period_no,period_start,period_end,due_at,amount_fen) VALUES(?,?,?,?,?,?)",id,period,java.sql.Date.valueOf(start),java.sql.Date.valueOf(stop),Timestamp.from(due),amount);
        }
        db.update("UPDATE lease_intent SET owner_confirmed=TRUE,version=version+1 WHERE id=?",intent.id());
        promotion.event(actor,"CONTRACT",id,"INVITE","房东已签署并发送合同邀请");return detail(id,actor);
    }

    /** 租客签署固定内容，签名和时间只取服务端身份与时钟。 */
    @Transactional(propagation=Propagation.NEVER)
    public Contract sign(long id,Sign input,BusinessActor actor){
        var info=db.one("SELECT unit_id,tenant_signed_at FROM lease_contract WHERE id=? AND tenant_user_id=?",id,actor.userId());
        if(info==null)throw missing();
        if(info.time("tenant_signed_at")!=null)return coordination.transaction(()->signLocal(id,input,actor));
        long unit=info.number("unit_id");
        return coordination.run("SIGN:"+id,"CHANGE",unit,actor.userId(),directory.unit(unit),null,()->{},
                p->new TradeReservations.Commit<>(signLocal(id,input,actor),id));
    }
    private Contract signLocal(long id,Sign input,BusinessActor actor){
        Row contract=lock(id);if(actor.userId()!=contract.number("tenant_user_id"))throw missing();
        if(!contract.text("body_sha256").equals(input.bodySha256()) || !hash(contract.text("body_text")).equals(input.bodySha256()))throw conflict("合同内容已变化，请重新查看");
        if(contract.time("tenant_signed_at")!=null)return detail(id,actor);
        Row intent=db.one("SELECT status FROM lease_intent WHERE id=?",contract.number("intent_id"));
        if(!contract.text("status").equals("PENDING_SIGNATURE") || !intent.text("status").equals("DRAFT") || expired(contract.time("deadline"),Instant.now()))throw conflict("合同已到期或不在待签署阶段");
        if(contract.number("version")!=input.version())throw conflict("合同状态已变化，请刷新");
        String username=db.one("SELECT username FROM trade_party WHERE id=?",actor.userId()).text("username");
        db.update("UPDATE lease_contract SET tenant_signature=?,tenant_signed_at=CURRENT_TIMESTAMP(3),status='SIGNED',version=version+1 WHERE id=?",username,id);
        db.update("UPDATE lease_intent SET tenant_confirmed=TRUE,version=version+1 WHERE id=?",contract.number("intent_id"));
        promotion.event(actor,"CONTRACT",id,"SIGN","租客已签署合同，待支付首期租金");return detail(id,actor);
    }

    /** 待签署或待首付阶段由参与者取消，释放成交预留并关闭未付账单。 */
    public Contract cancel(long id,Action input,BusinessActor actor){
        Row contract=lock(id);participant(contract,actor);
        if(contract.text("status").equals("CANCELLED"))return detail(id,actor);
        if(contract.number("version")!=input.version())throw conflict("合同状态已变化，请刷新");
        Row intent=db.one("SELECT version FROM lease_intent WHERE id=?",contract.number("intent_id"));
        leases.cancel(contract.number("intent_id"),new Action(intent.number("version"),input.reason()),actor);return detail(id,actor);
    }

    /** 按房源、预约、意向、合同的固定顺序加锁，供签署和租金付款复用。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public Row lock(long id){
        Row contract=db.one("SELECT c.*,i.booking_id FROM lease_contract c JOIN lease_intent i ON i.id=c.intent_id WHERE c.id=?",id);if(contract==null)throw missing();
        bookings.locked(contract.number("booking_id"));db.one("SELECT id FROM lease_intent WHERE id=? FOR UPDATE",contract.number("intent_id"));
        return db.one("SELECT c.*,i.booking_id FROM lease_contract c JOIN lease_intent i ON i.id=c.intent_id WHERE c.id=? FOR UPDATE",id);
    }

    /** 有界读取本人合同，管理员可以查看全部合同队列。 */
    @Transactional(readOnly=true)
    public PageResult<Contract> list(BusinessActor actor,int page,int size){
        if (actor.roles().contains("ROLE_ADMIN")) return page(page, size, "");
        return page(page, size, " WHERE c.owner_user_id=? OR c.tenant_user_id=?", actor.userId(), actor.userId());
    }

    /** 管理员按合同编号与状态分页核对合同和账单，筛选条件同时用于结果及总数。 */
    @Transactional(readOnly=true)
    public PageResult<Contract> reviewQueue(BusinessActor actor, Long id, String status, int page, int size) {
        var filter = ReviewQueue.CONTRACTS.filter(actor, id, status);
        return page(page, size, filter.sql(), filter.values());
    }

    /** 按本人租客或房东身份读取合同，两个工作台的分页和总数均独立计算。 */
    @Transactional(readOnly=true)
    public PageResult<Contract> personalList(BusinessActor actor,String perspective,int page,int size){
        String column=switch(perspective){case "tenant"->"c.tenant_user_id";case "owner"->{actor.require("OWNER");yield "c.owner_user_id";}default->throw bad("合同视角不合法");};
        return page(page, size, " WHERE "+column+"=?", actor.userId());
    }

    /** 每页一条合同查询、一条批量账单查询及总数，避免为每份合同重复查询预约款和账单。 */
    private PageResult<Contract> page(int page, int size, String filter, Object... args) {
        PageResult.validate(page, size);
        var values = new ArrayList<>(Arrays.asList(args));
        values.add(size);
        values.add((page - 1) * size);
        List<Row> rows = db.list(CONTRACT_VIEW + filter + " ORDER BY c.id DESC LIMIT ? OFFSET ?", values.toArray());
        var bills = billsFor(rows);
        List<Contract> items = rows.stream().map(row -> view(row, bills.getOrDefault(row.number("id"), List.of()))).toList();
        return new PageResult<>(items, page, size, db.count("SELECT COUNT(*) FROM lease_contract c" + filter, args));
    }

    /** 读取包含签署及全部分期账单的合同详情，不向无关用户或创作者公开合同。 */
    @Transactional(readOnly=true)
    public Contract detail(long id,BusinessActor actor){
        Row row=db.one(CONTRACT_VIEW+" WHERE c.id=?",id);if(row==null)throw missing();
        if(!actor.roles().contains("ROLE_ADMIN"))participant(row,actor);return view(row);
    }

    /** 按出租方账号读取一份合同，兼有其他角色的房东也只能定位本人出租的合同。 */
    @Transactional(readOnly = true)
    public Contract ownerDetail(long id, BusinessActor actor) {
        actor.require("OWNER");
        Row row = db.one(CONTRACT_VIEW+" WHERE c.id=? AND c.owner_user_id=?", id, actor.userId());
        if (row == null) throw missing();
        return view(row);
    }

    /** 用账单编号定位当前租客的合同，查无此单与非本人账单均返回未找到。 */
    @Transactional(readOnly = true)
    public Contract tenantBill(long billId, BusinessActor actor) {
        Row row = db.one(CONTRACT_VIEW + " JOIN rent_bill rb ON rb.contract_id=c.id WHERE rb.id=? AND c.tenant_user_id=?",
                billId, actor.userId());
        if (row == null) throw missing();
        return view(row);
    }

    /** 将合同、签署情况和分期账单组装为同一份详情。 */
    private Contract view(Row r) {
        return view(r, billsFor(List.of(r)).getOrDefault(r.number("id"), List.of()));
    }

    /** 批量读取本页各合同的账单及实付、预约款抵扣和优惠券明细，按合同分组并保持期次顺序。 */
    private Map<Long, List<Bill>> billsFor(List<Row> contracts) {
        if (contracts.isEmpty()) return Map.of();
        var result = new HashMap<Long, List<Bill>>();
        String placeholders = String.join(",", Collections.nCopies(contracts.size(), "?"));
        Object[] ids = contracts.stream().map(r -> r.number("id")).toArray();
        for (Row b : db.list("""
                SELECT b.*,p.id payment_id,p.coupon_id,COALESCE(p.coupon_discount_fen,0) coupon_discount_fen,
                       COALESCE(p.credit_fen,0) credit_fen,COALESCE(p.paid_fen,0) paid_fen
                FROM rent_bill b LEFT JOIN rent_payment p ON p.bill_id=b.id
                WHERE b.contract_id IN (""" + placeholders + ") ORDER BY b.contract_id,b.period_no", ids)) {
            var bill = new Bill(b.number("id"), (int)b.number("period_no"), date(b,"period_start"), date(b,"period_end"),
                    b.time("due_at"), b.number("amount_fen"), b.text("status"), b.time("paid_at"), b.number("credit_fen"),
                    b.number("paid_fen"), b.nullable("payment_id"), b.nullable("coupon_id"), b.number("coupon_discount_fen"));
            result.computeIfAbsent(b.number("contract_id"), ignored -> new ArrayList<>()).add(bill);
        }
        return result;
    }

    /** 用预约时的房源快照、签署信息和已读取的账单组装合同视图，仅已付且尚未处置的预约款可抵租。 */
    private Contract view(Row r, List<Bill> bills) {
        long credit = "PAID".equals(r.text("deposit_status")) ? DepositService.AMOUNT_FEN : 0;
        OrderHome home = OrderHome.from(json.readTree(r.text("property_snapshot_json")), r.number("unit_id"));
        return new Contract(r.number("id"),r.number("intent_id"),r.number("booking_id"),r.number("unit_id"),r.number("owner_user_id"),r.number("tenant_user_id"),r.text("owner_username"),r.text("tenant_username"),r.number("monthly_rent_fen"),date(r,"start_date"),date(r,"end_date"),(int)r.number("term_months"),(int)r.number("payment_cycle_months"),r.text("body_text"),r.text("body_sha256"),r.text("status"),r.number("version"),r.time("deadline"),r.time("owner_signed_at"),r.time("tenant_signed_at"),r.text("tenant_signature"),credit,bills,home);
    }

    /** 校验合同参与者身份。 */
    private void participant(Row contract,BusinessActor actor){if(actor.userId()!=contract.number("owner_user_id") && actor.userId()!=contract.number("tenant_user_id"))throw missing();}
    /** 将JDBC日期转为合同约定的日历日期。 */
    private LocalDate date(Row row,String key){return LocalDate.parse(row.text(key));}
    /** 计算固定合同文本摘要，防止客户端签署旧页面内容。 */
    private String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
