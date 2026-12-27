package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.dto.OrderHome;
import com.enjoyrent.booking.mq.WorkflowDeadline;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.ReviewQueue;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.TradeFacts;
import com.enjoyrent.transport.Attribution.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 租赁意向和成交业务服务，负责选择最新有效到场归属、完整成交预算、双方凭证及人工审核。24小时未提交则释放，审核和争议保留冻结；成交仅影响当前出租对象，不改变其他房间状态。 */
@Service @RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class LeaseService {
    private static final String INTENT_BOOKING = " FROM lease_intent i JOIN booking b ON b.id=i.booking_id ";
    private static final String INTENT_FIELDS = """
            SELECT i.*, b.property_snapshot_json, c.id contract_id, c.status contract_status,
                   c.owner_signed_at, c.tenant_signed_at, bill.id first_bill_id,
            COALESCE(ou.display_name,ou.username) owner_name, COALESCE(tu.display_name,tu.username) tenant_name
            """;
    private static final String INTENT_TABLES = INTENT_BOOKING + """
            JOIN trade_party ou ON ou.id=i.owner_user_id JOIN trade_party tu ON tu.id=i.tenant_user_id
            LEFT JOIN lease_contract c ON c.intent_id=i.id
            LEFT JOIN rent_bill bill ON bill.contract_id=c.id AND bill.period_no=1
            """;
    private static final String READ_INTENT = INTENT_FIELDS + INTENT_TABLES;
    private static final String REVIEW_INTENT = INTENT_FIELDS + BookingService.REVIEWER_OWNS
            + INTENT_TABLES + BookingService.REVIEWER_JOIN;
    private final BusinessStore db;
    private final BookingService bookings;
    private final TradeFacts promotion;
    private final FundsJobs wallet;
    private final DepositService deposit;
    private final TradeDirectory directory;
    private final TradeReservations coordination;
    private final ObjectMapper json;
    @Autowired private ApplicationEventPublisher events = event -> {};

    /** 房东确认同租客同出租对象意向时，按创建时间及ID选择最新有效到场并固定来源。 */
    @Transactional(propagation=Propagation.NEVER)
    public Intent create(long bookingId,Action input,BusinessActor actor){
        return withIntent(bookingId,input,actor,java.util.function.Function.identity());
    }

    @Transactional(propagation=Propagation.NEVER)
    public <T>T withIntent(long bookingId,Action input,BusinessActor actor,java.util.function.Function<Intent,T> work){
        var original=db.one("SELECT * FROM booking WHERE id=?",bookingId);
        if(original==null)throw missing();
        bookings.owner(original,actor);
        bookings.version(original,input.version());
        long unit=original.number("unit_id");
        var selected=db.one("""
            SELECT * FROM booking WHERE tenant_user_id=? AND unit_id=? AND status='ARRIVED'
            ORDER BY created_at DESC,id DESC LIMIT 1
            """,original.number("tenant_user_id"),unit);
        if(selected==null)throw conflict("没有同租客同出租对象的有效到场，跨对象须人工核查");
        long chosen=selected.number("id");
        var existing=db.one("""
            SELECT id,booking_id FROM lease_intent WHERE unit_id=? AND status IN ('DRAFT','REVIEW','DISPUTED','ACTIVE')
            """,unit);
        if(existing!=null){
            if(existing.number("booking_id")!=chosen)throw conflict("出租对象已有有效意向或租赁");
            return coordination.transaction(()->{
                bookings.locked(bookingId);
                var prior=locked(existing.number("id"));
                if(!Set.of("DRAFT","REVIEW","DISPUTED","ACTIVE").contains(prior.text("status")))throw conflict("意向已变更");
                return work.apply(view(row(prior.number("id")),actor));
            });
        }
        Source source=bookings.source(selected);
        var home=directory.unit(unit);
        if(home.owner()!=actor.userId() || home.ownerRef()!=original.number("verified_owner_id"))throw forbidden();
        var amount=source!=null && source.dealFen()>0?
                new TradeReservations.Budget("INTENT_"+chosen,actor.userId(),"DEAL_REWARD",source.dealFen()):null;
        return coordination.run("INTENT:"+unit,"INTENT",unit,actor.userId(),home,amount,()->{},prepared->{
            Intent intent=createLocal(bookingId,input,actor,chosen,prepared.hold());
            return new TradeReservations.Commit<>(work.apply(intent),intent.id());
        });
    }

    private Intent createLocal(long bookingId,Action input,BusinessActor actor,long chosen,Long hold){
        Row original=bookings.locked(bookingId);bookings.owner(original,actor);bookings.version(original,input.version());
        // 已接受且核实到场的历史权益不因后来下架或合作撤销失效；占用由有效意向唯一约束保护。
        Row selected=db.one("SELECT * FROM booking WHERE tenant_user_id=? AND unit_id=? AND status='ARRIVED' ORDER BY created_at DESC,id DESC LIMIT 1 FOR UPDATE",original.number("tenant_user_id"),original.number("unit_id"));if(selected==null)throw conflict("没有同租客同出租对象的有效到场，跨对象须人工核查");
        if(selected.number("id")!=chosen || db.count("""
            SELECT COUNT(*) FROM lease_intent WHERE unit_id=? AND status IN ('DRAFT','REVIEW','DISPUTED','ACTIVE')
            """,original.number("unit_id"))!=0)throw conflict("有效到场或意向已变化，请重新核对");
        // 一次到场只允许产生一笔成交奖励。原合同结束或奖励冲正后不能再次预留同一来源。
        if (db.count("SELECT COUNT(*) FROM reward_claim WHERE booking_id=? AND kind='DEAL_REWARD'",
                selected.number("id")) > 0) {
            throw conflict("该预约已产生成交奖励，请在新的有效到场后发起意向");
        }
        Instant deadline = Instant.now().plus(Duration.ofHours(24)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        Source source=bookings.source(selected);long id=db.insert("INSERT INTO lease_intent(booking_id,unit_id,tenant_user_id,owner_user_id,source_json,owner_evidence_json,tenant_evidence_json,deadline) VALUES(?,?,?,?,?,'[]','[]',?)",selected.number("id"),selected.number("unit_id"),selected.number("tenant_user_id"),selected.number("owner_user_id"),source==null?null:json.writeValueAsString(source),Timestamp.from(deadline));
        events.publishEvent(new WorkflowDeadline(WorkflowDeadline.Kind.INTENT_DUE, id, deadline));
        db.update("UPDATE lease_intent SET deal_reservation_id=? WHERE id=?",hold,id);event(actor,id,"CREATE",input.reason());return view(row(id),actor);
    }

    /** 双方分别确认线下签约和首租支付，凭证齐备后才进入审核，客户端无法替另一方确认。 */
    @Transactional(propagation=Propagation.NEVER)
    public Intent confirm(long id,Confirm input,BusinessActor actor){
        directory.files(actor.userId(),input.evidenceFileIds());
        return coordination.transaction(()->confirmLocal(id,input,actor));
    }
    private Intent confirmLocal(long id,Confirm input,BusinessActor actor){
        Row intent=locked(id);participant(intent,actor);bookings.version(intent,input.version());if(!intent.text("status").equals("DRAFT") || expired(intent.time("deadline"),Instant.now()))throw conflict("意向已到期或正在审核");
        if(db.count("SELECT COUNT(*) FROM lease_contract WHERE intent_id=?",id)>0)throw conflict("线上合同请查看合同后签署，并在平台支付首期租金");
        if(!input.signed() || !input.firstRentPaid())throw bad("须确认已签约并支付线下首笔租金");
        if(new HashSet<>(input.evidenceFileIds()).size()!=input.evidenceFileIds().size())throw bad("成交凭证不能重复");
        boolean owner=actor.userId()==intent.number("owner_user_id");String evidence=json.writeValueAsString(input.evidenceFileIds());
        if(owner)db.update("UPDATE lease_intent SET owner_confirmed=TRUE,owner_evidence_json=?,version=version+1 WHERE id=?",evidence,id);
        else db.update("UPDATE lease_intent SET tenant_confirmed=TRUE,tenant_evidence_json=?,version=version+1 WHERE id=?",evidence,id);
        db.update("UPDATE lease_intent SET status='REVIEW' WHERE id=? AND owner_confirmed=TRUE AND tenant_confirmed=TRUE",id);event(actor,id,"CONFIRM","已确认签约及首笔租金，提交本人凭证");return view(row(id),actor);
    }

    /** 管理员审核双方凭证，批准时执行预约款抵租并创建独立完整成交奖励。 */
    @Transactional(propagation=Propagation.NEVER)
    public Intent review(long id,Decision input,BusinessActor actor){
        actor.require("ADMIN");
        directory.owners(List.of(actor.userId()));
        if(!input.approve())return coordination.transaction(()->reviewLocal(id,input,actor));
        Row evidence=row(id);
        bookings.version(evidence,input.version());
        directory.files(evidence.number("owner_user_id"),ids(evidence.text("owner_evidence_json")));
        directory.files(evidence.number("tenant_user_id"),ids(evidence.text("tenant_evidence_json")));
        long unit=evidence.number("unit_id");
        var home=directory.unit(unit);
        if(home.owner()!=evidence.number("owner_user_id"))throw conflict("房源归属已变更");
        return coordination.run("LEASE:"+unit,"LEASE",unit,actor.userId(),home,null,()->{},p->
                new TradeReservations.Commit<>(reviewLocal(id,input,actor),id));
    }
    private Intent reviewLocal(long id,Decision input,BusinessActor actor){
        actor.require("ADMIN");Row intent=locked(id);independent(intent,actor);bookings.version(intent,input.version());if(!Set.of("REVIEW","DISPUTED").contains(intent.text("status")))throw conflict("意向不在审核或争议中");
        if(input.approve()){
            if(db.count("SELECT COUNT(*) FROM lease_contract WHERE intent_id=?",id)>0)throw conflict("线上合同由首期租金支付确认成交，不能人工标记付款成功");
            if(intent.number("owner_confirmed")==0 || intent.number("tenant_confirmed")==0)throw conflict("双方尚未全部确认");
            Row payment=db.one("SELECT status FROM booking_payment WHERE booking_id=?",intent.number("booking_id"));if(payment!=null && payment.text("status").equals("PAID"))deposit.dispose(intent.number("booking_id"),"RENT_CREDIT","成交确认，未退款预约款抵首租");
            createDealReward(intent);
        }else release(intent,"成交审核未通过");
        db.update("UPDATE lease_intent SET status=?,review_reason=?,version=version+1 WHERE id=?",input.approve()?"ACTIVE":"REJECTED",input.reason(),id);
        promotion.release("INTENT",id);
        if(!input.approve())syncContract(id,"CANCELLED",true);
        event(actor,id,input.approve()?"APPROVE":"REJECT",input.reason());return view(row(id),actor);
    }

    /** 已签线上合同的首期付款在同一事务中确认成交，不能通过旧凭证接口绕过支付记录。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public void activateFromContract(long id){
        Row intent=locked(id);if(intent.text("status").equals("ACTIVE"))return;
        if(!intent.text("status").equals("DRAFT") || expired(intent.time("deadline"),Instant.now()))throw conflict("签约付款期限已过或意向状态已变化");
        Row contract=db.one("SELECT * FROM lease_contract WHERE intent_id=? FOR UPDATE",id);
        if(contract==null || !contract.text("status").equals("SIGNED") || contract.time("tenant_signed_at")==null
            || db.count("SELECT COUNT(*) FROM rent_bill b JOIN rent_payment p ON p.bill_id=b.id WHERE b.contract_id=? AND b.period_no=1 AND b.status='PAID'",contract.number("id"))!=1)throw conflict("合同尚未签署或首期租金尚未支付");
        createDealReward(intent);
        db.update("UPDATE lease_intent SET status='ACTIVE',version=version+1 WHERE id=?",id);
        db.update("UPDATE lease_contract SET status='ACTIVE',version=version+1 WHERE id=?",contract.number("id"));
        promotion.release("INTENT",id);
        promotion.systemEvent("CONTRACT",contract.number("id"),"ACTIVATE","合同已签署且首期租金已支付，成交确认完成");
    }

    /** 待签约双方可取消意向，审核及争议中必须由管理员处理，已成立到场奖励不受影响。 */
    public Intent cancel(long id,Action input,BusinessActor actor){Row intent=locked(id);participant(intent,actor);bookings.version(intent,input.version());if(!intent.text("status").equals("DRAFT"))throw conflict("审核、争议或生效租赁须人工处理");release(intent,"双方取消待签约意向");db.update("UPDATE lease_intent SET status='CANCELLED',review_reason=?,version=version+1 WHERE id=?",input.reason(),id);syncContract(id,"CANCELLED",true);event(actor,id,"CANCEL",input.reason());return view(row(id),actor);}

    /** 参与方对未结算成交提出争议，审核和预算保持冻结，不自动追回已结算收益。 */
    public Intent dispute(long id, Action input, BusinessActor actor) {
        Row intent = locked(id);
        participant(intent, actor);
        bookings.version(intent, input.version());
        String status = intent.text("status");
        if ("ACTIVE".equals(status)) throw conflict("已成交的解约请提交运营申诉，不能重新审核或自动追回奖励");
        if (!Set.of("DRAFT", "REVIEW").contains(status)) throw conflict("当前意向无法提出争议");
        if ("DRAFT".equals(status) && expired(intent.time("deadline"), Instant.now())) {
            throw conflict("意向已到期，不能再冻结预留，请刷新记录");
        }
        db.update("UPDATE lease_intent SET status='DISPUTED',review_reason=?,version=version+1 WHERE id=?",
                input.reason(), id);
        syncContract(id, "DISPUTED", false);
        event(actor, id, "DISPUTE", input.reason());
        return view(row(id), actor);
    }

    /** 24小时仍未进入审核的意向关闭并释放成交预算，审核和争议不被定时任务释放。 */
    public void expire(long id) { expire(id, null); }

    /** 锁定意向后复核截止时间，仅在同一期任务尚未到期时返回 false 供重试。已过期的草稿释放成交预留并同步合同状态。 */
    public boolean expire(long id, Instant expectedAt) {
        Row intent = locked(id);
        Instant deadline = intent.time("deadline");
        if (!"DRAFT".equals(intent.text("status")) || (expectedAt != null && !expectedAt.equals(deadline))) return true;
        if (!expired(deadline, Instant.now())) return false;
        release(intent, "24小时未完成签约确认及首期付款");
        db.update("UPDATE lease_intent SET status='EXPIRED',version=version+1 WHERE id=?", id);
        syncContract(id, "EXPIRED", true);
        return true;
    }

    /** 管理员登记已成交租赁解除，停止占用当前房间，历史奖励和流水不自动更改。 */
    @Transactional(propagation=Propagation.NEVER)
    public Intent end(long id,Action input,BusinessActor actor){
        actor.require("ADMIN");
        directory.owners(List.of(actor.userId()));
        return coordination.transaction(()->endLocal(id,input,actor));
    }
    private Intent endLocal(long id,Action input,BusinessActor actor){actor.require("ADMIN");Row intent=locked(id);independent(intent,actor);bookings.version(intent,input.version());if(!intent.text("status").equals("ACTIVE"))throw conflict("租赁尚未生效或已经结束");db.update("UPDATE lease_intent SET status='ENDED',review_reason=?,version=version+1 WHERE id=?",input.reason(),id);syncContract(id,"ENDED",false);promotion.finishIntent(id);event(actor,id,"END_MANUALLY",input.reason());return view(row(id),actor);}

    /** 按意向固化的推广来源单独登记成交奖励并安排四十八小时后检查结算。没有来源或成交报价为零时跳过。 */
    private void createDealReward(Row intent) {
        Source source = bookings.source(intent);
        if (source == null || source.dealFen() <= 0) return;
        long amount = source.dealFen();
        Instant eligibleAt = Instant.now().plus(Duration.ofHours(48)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        long reward = db.insert("""
                INSERT INTO reward_claim(booking_id,intent_id,kind,owner_user_id,creator_user_id,
                    reservation_id,gross_fen,fee_fen,net_fen,eligible_at)
                VALUES(?,?,'DEAL_REWARD',?,?,?,?,?,?,?)
                """, intent.number("booking_id"), intent.number("id"), intent.number("owner_user_id"),
                source.creatorUserId(), intent.number("deal_reservation_id"), amount, fee(amount), amount - fee(amount),
                Timestamp.from(eligibleAt));
        events.publishEvent(new WorkflowDeadline(WorkflowDeadline.Kind.REWARD_DUE, reward, eligibleAt));
    }

    /** 合同沿用意向的占用和退出规则，关闭前期流程时一并取消尚未支付的账单。 */
    private void syncContract(long intentId,String status,boolean closeBills){
        db.update("UPDATE lease_contract SET status=?,version=version+1 WHERE intent_id=?",status,intentId);
        if(closeBills)db.update("UPDATE rent_bill SET status='CANCELLED' WHERE status='PENDING' AND contract_id IN (SELECT id FROM lease_contract WHERE intent_id=?)",intentId);
        if(status.equals("ENDED"))db.update("UPDATE rent_bill SET status='CANCELLED' WHERE status='PENDING' AND due_at>CURRENT_TIMESTAMP(3) AND contract_id IN (SELECT id FROM lease_contract WHERE intent_id=?)",intentId);
    }

    /** 本人或管理员查看意向，其他参与者看不到对方的私有凭证ID。 */
    @Transactional(readOnly=true)
    public Intent detail(long id,BusinessActor actor){Row intent=row(id);if(!actor.roles().contains("ROLE_ADMIN"))participant(intent,actor);return view(intent,actor);}

    /** 房东通知定位本人出租对象的意向，凭证只按当事人可见范围返回。 */
    @Transactional(readOnly = true)
    public Intent ownerDetail(long id, BusinessActor actor) {
        actor.require("OWNER");
        Row row = db.one(READ_INTENT + " WHERE i.id=? AND i.owner_user_id=?", id, actor.userId());
        if (row == null) throw missing();
        return view(row, new BusinessActor(actor.userId(), Set.of("ROLE_OWNER")));
    }

    /** 分页读取本人参与意向，管理员可读取全队列。 */
    @Transactional(readOnly=true)
    public PageResult<Intent> list(BusinessActor actor,int page,int size){
        boolean admin=actor.roles().contains("ROLE_ADMIN");
        return page(actor, page, size, admin ? "" : " WHERE i.owner_user_id=? OR i.tenant_user_id=?",
                "i.id DESC", admin ? new Object[]{} : new Object[]{actor.userId(),actor.userId()});
    }

    /** 管理员按意向编号和状态筛选，审核与解约沿用同一回避条件。 */
    @Transactional(readOnly=true)
    public PageResult<Intent> reviewQueue(BusinessActor actor, Long id, String status, int page, int size) {
        var filter = ReviewQueue.INTENTS.filter(actor, id, status);
        return page(actor, page, size, filter.sql(), "i.id DESC", filter.values());
    }

    /** 用户端只分页读取本人指定身份的业务，不沿用管理员的全局队列视角。 */
    @Transactional(readOnly=true)
    public PageResult<Intent> personalList(BusinessActor actor,String perspective,int page,int size){
        if ("tenant".equals(perspective)) return tenantSchedule(actor, page, size, null);
        if (!"owner".equals(perspective)) throw bad("业务视角不合法");
        actor.require("OWNER");
        var owner = new BusinessActor(actor.userId(), Set.of("ROLE_OWNER"));
        return page(owner, page, size, " WHERE i.owner_user_id=?", "i.id DESC", actor.userId());
    }

    /** 先由房源服务确认归属，再用同一本地快照读取租客范围、分页明细与总数。 */
    @Transactional(propagation=Propagation.NEVER)
    public PageResult<Intent> ownerIntents(BusinessActor actor, int page, int size, Long propertyId,
                                           Long tenantUserId, String keyword) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        if (keyword.length() > 100) throw bad("搜索词最多100字");
        if (propertyId != null && !Boolean.TRUE.equals(directory.call(
                "property", "/internal/workspace/owned", propertyId, Boolean.class))) throw missing();
        return coordination.snapshot(() -> ownerPage(actor.userId(), page, size, propertyId, tenantUserId, keyword));
    }

    private PageResult<Intent> ownerPage(long owner, int page, int size, Long propertyId,
                                         Long tenantUserId, String keyword) {
        var filter = new StringBuilder(" WHERE i.owner_user_id=?");
        var args = new ArrayList<Object>();
        args.add(owner);
        if (propertyId != null) {
            filter.append(" AND b.property_id=?");
            args.add(propertyId);
        }
        if (tenantUserId != null) {
            if (db.one("SELECT 1 FROM lease_intent WHERE owner_user_id=? AND tenant_user_id=? LIMIT 1", owner, tenantUserId) == null) throw missing();
            filter.append(" AND i.tenant_user_id=?");
            args.add(tenantUserId);
        }
        String q = keyword.strip().replaceFirst("^#", "");
        if (!q.isEmpty()) {
            filter.append((db.postgres() ? """
                     AND (POSITION(? IN CAST(i.id AS text))>0 OR POSITION(? IN (b.property_snapshot_json #>> '{input,title}'))>0
                     OR POSITION(? IN (b.property_snapshot_json #>> '{input,community}'))>0 OR EXISTS (
                     SELECT 1 FROM JSON_TABLE(b.property_snapshot_json,'$.units[*]' COLUMNS (
                       unit_id BIGINT PATH '$.id', unit_name VARCHAR(128) PATH '$.name')) u
                     WHERE u.unit_id=i.unit_id AND POSITION(? IN u.unit_name)>0))
                    """ : """
                     AND (POSITION(? IN CAST(i.id AS CHAR))>0 OR POSITION(? IN b.property_snapshot_json->>'$.input.title')>0
                     OR POSITION(? IN b.property_snapshot_json->>'$.input.community')>0 OR EXISTS (
                     SELECT 1 FROM JSON_TABLE(b.property_snapshot_json,'$.units[*]' COLUMNS (
                       unit_id BIGINT PATH '$.id', unit_name VARCHAR(128) PATH '$.name')) u
                     WHERE u.unit_id=i.unit_id AND POSITION(? IN u.unit_name)>0))
                    """));
            args.addAll(List.of(q, q, q, q));
        }
        return page(new BusinessActor(owner, Set.of("ROLE_OWNER")), page, size, filter.toString(), "i.id DESC", args.toArray());
    }

    /** 从通知定位时，以同一读快照计算目标意向所在的截止时间页。 */
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public PageResult<Intent> tenantSchedule(BusinessActor actor, int page, int size, Long focusId) {
        PageResult.validate(page,size);
        if (focusId != null) {
            Row target = db.one("SELECT deadline FROM lease_intent WHERE id=? AND tenant_user_id=?", focusId, actor.userId());
            if (target == null) throw missing();
            Timestamp deadline = Timestamp.from(target.time("deadline"));
            long before = db.count("SELECT COUNT(*) FROM lease_intent WHERE tenant_user_id=? AND (deadline < ? OR (deadline=? AND id < ?))",
                    actor.userId(), deadline, deadline, focusId);
            page = Math.toIntExact(before / size + 1);
        }
        var tenant = new BusinessActor(actor.userId(), Set.of("ROLE_TENANT"));
        return page(tenant, page, size, " WHERE i.tenant_user_id=?", "i.deadline ASC,i.id ASC", actor.userId());
    }

    /** 管理明细一次联查审核人的产权关系，个人视角只查询本人数据。 */
    private PageResult<Intent> page(BusinessActor actor, int page, int size, String filter, String order, Object... params) {
        PageResult.validate(page, size);
        boolean review = actor.roles().contains("ROLE_ADMIN");
        var args = new ArrayList<>(Arrays.asList(params));
        if (review) args.addFirst(actor.userId());
        args.add(size);
        args.add((long)(page-1)*size);
        var items = db.list((review ? REVIEW_INTENT : READ_INTENT) + filter + " ORDER BY " + order + " LIMIT ? OFFSET ?", args.toArray())
                .stream().map(r -> view(r,actor)).toList();
        return new PageResult<>(items, page, size, db.count("SELECT COUNT(*)" + INTENT_BOOKING + filter, params));
    }

    /** 固定房源、预约、意向的锁顺序，避免与付款及退款产生相反锁序。 */
    private Row locked(long id) {
        Row intent = row(id);
        bookings.locked(intent.number("booking_id"));
        return db.one("""
                SELECT i.*, b.verified_owner_id FROM lease_intent i JOIN booking b ON b.id=i.booking_id
                WHERE i.id=? FOR UPDATE
                """, id);
    }
    /** 读取内部意向记录。 */
    private Row row(long id){Row result=db.one(READ_INTENT+" WHERE i.id=?",id);if(result==null)throw missing();return result;}
    /** 校验意向双方身份。 */
    private void participant(Row intent,BusinessActor actor){if(actor.userId()!=intent.number("owner_user_id") && actor.userId()!=intent.number("tenant_user_id"))throw missing();}
    /** 拒绝房东、租客或受益创作者审核自己参与的成交。 */
    private void independent(Row intent, BusinessActor actor) {
        bookings.requireIndependentReviewer(intent, actor);
    }
    /** 全额释放意向专用成交预留。 */
    private void release(Row intent,String reason){
        promotion.finishIntent(intent.number("id"));
        if(intent.nullable("deal_reservation_id")!=null)
            wallet.release(intent.number("owner_user_id"),intent.number("deal_reservation_id"),reason);
    }
    /** 解析固定格式的文件ID数组。 */
    private List<Long> ids(String value){List<Long> result=new ArrayList<>();for(var node:json.readTree(value))result.add(node.asLong());return result;}
    /** 输出按访问者裁剪的意向响应，完整合作快照保持只读。 */
    private Intent view(Row row,BusinessActor actor){
        boolean admin = actor.roles().contains("ROLE_ADMIN");
        var home = OrderHome.from(json.readTree(row.text("property_snapshot_json")),row.number("unit_id"));
        Source original = bookings.source(row);
        Boolean blocked = row.values().containsKey("reviewer_owns") ? bookings.reviewBlocked(row, original, actor.userId()) : null;
        return new Intent(row.number("id"),row.number("booking_id"),row.number("unit_id"),row.number("tenant_user_id"),
                row.number("owner_user_id"),row.text("status"),row.number("version"),row.time("deadline"),
                row.number("owner_confirmed")!=0,row.number("tenant_confirmed")!=0,
                admin || actor.userId()==row.number("owner_user_id") ? ids(row.text("owner_evidence_json")) : List.of(),
                admin || actor.userId()==row.number("tenant_user_id") ? ids(row.text("tenant_evidence_json")) : List.of(),
                original,row.text("review_reason"),row.nullable("contract_id"),home,row.text("contract_status"),
                row.time("owner_signed_at"),row.time("tenant_signed_at"),row.nullable("first_bill_id"),
                row.text("owner_name"),row.text("tenant_name"),blocked);
    }
    /** 保存与意向状态共同提交的人工操作记录。 */
    private void event(BusinessActor actor,long id,String action,String reason){promotion.event(actor,"INTENT",id,action,reason);}
}
