package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.dto.OrderHome;
import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.booking.mq.WorkflowDeadline;
import com.enjoyrent.common.business.OperationAudit;
import com.enjoyrent.booking.mq.BookingOutbox.Accepted;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.ReviewQueue;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.TradeFacts;
import com.enjoyrent.transport.Attribution.Source;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 预约生命周期业务服务，协调固定推广来源、房东预算、独立预约款、取消和到场核验。统一先锁房源再锁预约，产权人行锁保证跨房间的30天到场去重；真实时间到期由消息和数据库补查共同驱动。 */
@Service @RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class BookingService {
    private static final Duration PAYMENT_WINDOW = Duration.ofMinutes(15);
    private static final ZoneId CALENDAR_ZONE = ZoneId.of("Asia/Shanghai");
    /** 单条、列表和日历均一次取回预约款和待协商时间，避免逐条查询。 */
    private static final String BOOKING_FIELDS = """
            SELECT b.*,p.status AS payment_status,p.amount_fen AS deposit_fen,
                   r.proposed_by_user_id,r.starts_at AS proposed_at,r.reason AS reschedule_reason,release_job.state AS release_status
            """;
    private static final String BOOKING_TABLES = """
            FROM booking b LEFT JOIN booking_payment p ON p.booking_id=b.id
            LEFT JOIN booking_reschedule r ON r.booking_id=b.id AND r.status='PENDING'
            LEFT JOIN funds_job release_job ON release_job.operation_id=CONCAT('RELEASE_',b.arrival_reservation_id)
            """;
    private static final String BOOKING_VIEW = BOOKING_FIELDS + BOOKING_TABLES;
    /** 预约与意向队列均使用预约时固定的产权人。每个审核账号至多对应一条档案，分页顺序不变。 */
    static final String REVIEWER_OWNS = ", (reviewer.user_id IS NOT NULL) AS reviewer_owns ";
    static final String REVIEWER_JOIN = """
            LEFT JOIN trade_owner reviewer ON reviewer.user_id=? AND reviewer.verified_owner_id=b.verified_owner_id
            """;
    private static final String BOOKING_REVIEW = BOOKING_FIELDS + REVIEWER_OWNS + BOOKING_TABLES + REVIEWER_JOIN;
    private final BusinessStore db;
    private final TradeFacts promotion;
    private final FundsJobs wallet;
    private final DemoPolicy simulation;
    private final DepositService deposit;
    private final BookingOutbox outbox;
    private final OperationAudit audits;
    private final ApplicationEventPublisher events;
    @Value("${app.booking.mq-enabled:false}")
    private boolean mqEnabled;
    @Value("${app.booking.async-accept-notice-enabled:true}")
    private boolean asyncAcceptNotice;
    private final ObjectMapper json;
    private final TradeDirectory directory;
    private final TradeReservations coordination;
    @Autowired(required = false)
    @Qualifier("bookingPaymentClock")
    private Clock paymentClock = Clock.systemUTC();

    /** 创建预约并一次性固定当前房源版本和最近60天有效推广来源。 */
    @Transactional(propagation=Propagation.NEVER)
    public Booking create(Create input,BusinessActor actor){
        return createChecked(input,actor,false);
    }

    @Transactional(propagation=Propagation.NEVER)
    public Booking createChecked(Create input,BusinessActor actor,boolean assistant){
        Instant starts=input.startsAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        Booking old=repeated(input,actor,starts);
        if(old!=null)return old;
        var home=directory.unit(input.unitId());
        checkSelection(input,home);
        BookingRescheduleService.requireFuture(starts);
        if(directory.related(home,actor.userId()))throw forbidden();
        String scope="B:"+actor.userId()+":"+input.requestId();
        try{
            return coordination.run(scope,"BOOK",input.unitId(),actor.userId(),home,null,()->{},
                    prepare->{
                promotion.lock("TENANT",actor.userId());
                promotion.lockUnit(input.unitId());
                if(repeated(input,actor,starts)!=null)throw conflict("预约已创建");
                requireFree(input.unitId(),actor,starts,assistant);
                var snapshot=(tools.jackson.databind.node.ObjectNode)json.readTree(home.snapshot());
                ((tools.jackson.databind.node.ObjectNode)snapshot.path("input")).put("address",prepare.address());
                long id=db.insert("""
                    INSERT INTO booking(unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,request_id,
                    starts_at,property_snapshot_json,source_json) VALUES(?,?,?,?,?,?,?,?,?)
                    """,input.unitId(),home.id(),actor.userId(),home.owner(),home.ownerRef(),input.requestId().toString(),
                    Timestamp.from(starts),json.writeValueAsString(snapshot),prepare.source()==null?null:json.writeValueAsString(prepare.source()));
                event(actor,id,"CREATE","预约创建，推广归属已固定");
                return new TradeReservations.Commit<>(view(row(id),actor),id);
            });
        }catch(org.springframework.web.server.ResponseStatusException ex){
            Booking retry=repeated(input,actor,starts);
            if(retry!=null)return retry;
            throw ex;
        }
    }

    private Booking repeated(Create input,BusinessActor actor,Instant starts){
        Row prior=db.one("""
            SELECT b.*,COALESCE(r.requested_starts_at,b.starts_at) original_time FROM booking b
            LEFT JOIN booking_reschedule r ON r.booking_id=b.id WHERE b.tenant_user_id=? AND b.request_id=?
            """,actor.userId(),input.requestId().toString());
        if(prior==null)return null;
        if(prior.number("unit_id")!=input.unitId() || !prior.time("original_time").equals(starts) ||
                (input.propertyId()!=null && prior.number("property_id")!=input.propertyId()))
            throw conflict("同一请求标识不能用于不同预约");
        return view(prior,actor);
    }

    public void checkSelection(Create input,com.enjoyrent.transport.Inventory.Listing home){
        if(input.propertyId()!=null && input.propertyId()!=home.id())
            throw conflict("房源资料已更新，请重新选择");
        for(var item:json.readTree(home.snapshot()).path("units")){
            if(item.path("id").asLong()==input.unitId()){
                if(input.monthlyRentFen()!=null && item.path("monthlyRentFen").asLong()!=input.monthlyRentFen())
                    throw conflict("月租已调整，请重新核对");
                if(input.revision()!=null && input.revision()!=home.version())
                    throw conflict("房源资料已更新，请重新核对");
                return;
            }
        }
        throw conflict("房间已下架");
    }

    public void requireFree(long unit,BusinessActor actor,Instant starts,boolean assistant){
        BookingRescheduleService.requireFuture(starts);
        if(db.count("SELECT COUNT(*) FROM lease_intent WHERE unit_id=? AND status='ACTIVE'",unit)>0)
            throw conflict("该出租对象已出租");
        if(db.count("""
            SELECT COUNT(*) FROM booking WHERE tenant_user_id=? AND unit_id=?
            AND status IN ('REQUESTED','ACCEPTED','PAID','REVIEW')
            """,actor.userId(),unit)>0)throw conflict("请先处理该出租对象已有预约");
        if(assistant && db.count("""
            SELECT COUNT(*) FROM booking WHERE tenant_user_id=? AND starts_at=?
            AND status IN ('REQUESTED','ACCEPTED','PAID')
            """,actor.userId(),Timestamp.from(starts))>0)throw conflict("这个时间你已有看房安排，请换一个时间");
    }

    @Transactional(propagation=Propagation.NEVER)
    public Booking accept(long id,Action input,BusinessActor actor){
        Row request=row(id);
        owner(request,actor);
        if(!"REQUESTED".equals(request.text("status")))throw conflict("预约已处理");
        version(request,input.version());
        long unit=request.number("unit_id"),tenant=request.number("tenant_user_id");
        var home=directory.unit(unit);
        if(home.owner()!=actor.userId() || home.ownerRef()!=request.number("verified_owner_id"))throw conflict("产权已变化");
        if(directory.related(home,tenant))throw conflict("租客已关联该产权人，请取消本次预约");
        Source source=source(request);
        TradeReservations.Budget amount=source==null || source.arrivalFen()==0?null:
                new TradeReservations.Budget("BOOKING_"+id,actor.userId(),"ARRIVAL_REWARD",source.arrivalFen());
        return coordination.run("ACCEPT:"+id,"CHANGE",unit,actor.userId(),home,amount,()->{
            if(source!=null)directory.attribution(tenant,unit,source);
        }, prepared->new TradeReservations.Commit<>(acceptLocal(id,input,actor,prepared.hold()),id));
    }

    private Booking acceptLocal(long id, Action input, BusinessActor actor,Long reservation) {
        Row booking = locked(id);
        owner(booking, actor);
        if (!booking.text("status").equals("REQUESTED")) {
            throw conflict("预约已处理");
        }
        version(booking, input.version());
        if(db.count("SELECT COUNT(*) FROM lease_intent WHERE unit_id=? AND status='ACTIVE'",booking.number("unit_id"))>0)
            throw conflict("该出租对象已出租");
        if(promotion.self(booking,booking.number("tenant_user_id")))throw conflict("该租客已关联产权人");
        Instant deadline = paymentClock.instant().plus(PAYMENT_WINDOW);
        if (booking.time("starts_at").isBefore(deadline)) {
            throw conflict("开始时间不足15分钟，请重新约定时间");
        }
        db.update("""
                UPDATE booking SET status='ACCEPTED', arrival_reservation_id=?, payment_deadline=?, version=version+1
                WHERE id=?
                """, reservation, Timestamp.from(deadline), id);
        Long eventId = null;
        if (mqEnabled && asyncAcceptNotice) {
            eventId = audits.audit(actor, "BOOKING", id, "ACCEPT", input.reason());
        } else {
            event(actor, id, "ACCEPT", input.reason());
        }
        outbox.register(id, eventId);
        if (mqEnabled) {
            events.publishEvent(new Accepted(id, eventId));
        }
        return view(row(id), actor);
    }

    /** 仅在演示环境由租客本人支付固定50元，付款截止与超时处理通过同一预约锁互斥。 */
    public Booking pay(long id,BusinessActor actor){
        if(!simulation.enabled())throw forbidden();Row booking=locked(id);tenant(booking,actor);
        if(Set.of("PAID","ARRIVED").contains(booking.text("status")))return view(booking,actor);
        if(!booking.text("status").equals("ACCEPTED") || paymentExpired(booking))throw conflict("预约不在有效付款期内");
        deposit.pay(id);db.update("UPDATE booking SET status='PAID',version=version+1 WHERE id=?",id);event(actor,id,"SIMULATED_PAY","服务器固定50元");return view(row(id),actor);
    }

    /** 当事人取消，房东取消或提前两小时取消全退，临近租客取消保留资金进入人工核查。 */
    public Booking cancel(long id,Action input,BusinessActor actor){
        Row booking=locked(id);participant(booking,actor);if(booking.text("status").equals("CANCELLED"))return view(booking,actor);version(booking,input.version());
        if(!Set.of("REQUESTED","ACCEPTED","PAID").contains(booking.text("status")))throw conflict("当前状态请通过争议处理");
        boolean review=actor.userId()==booking.number("tenant_user_id") && booking.text("status").equals("PAID") && booking.time("starts_at").isBefore(Instant.now().plus(Duration.ofHours(2)));
        if(!review){release(booking,"预约取消");deposit.dispose(id,"REFUNDED","预约取消全额退款");}
        invalidateReschedule(id);
        db.update("UPDATE booking SET status=?,review_reason=?,version=version+1 WHERE id=?",review?"REVIEW":"CANCELLED",input.reason(),id);event(actor,id,review?"LATE_CANCEL_REVIEW":"CANCEL",input.reason());return view(row(id),actor);
    }

    /** 消息或补查触发付款超时，重新读取权威状态，重复投递与已付款预约均不再释放。 */
    public boolean timeout(long id){
        Row booking=locked(id);if(!booking.text("status").equals("ACCEPTED"))return true;
        if(!paymentExpired(booking))return false;
        invalidateReschedule(id);
        release(booking,"超过15分钟未付款");db.update("UPDATE booking SET status='EXPIRED',version=version+1 WHERE id=?",id);event(system(booking),id,"PAYMENT_TIMEOUT","15分钟付款期到期");return true;
    }

    /** 按预约付款时钟核对原付款截止时间，供支付超时和改约共用。 */
    boolean paymentExpired(Row row) {
        return expired(row.time("payment_deadline"),paymentClock.instant());
    }

    /** 使尚待确认的改约提议失效，保留双方已经处理的记录。 */
    private void invalidateReschedule(long id) {
        db.update("UPDATE booking_reschedule SET status='INVALIDATED' WHERE booking_id=? AND status='PENDING'",id);
    }

    /** 记录一次真实Broker消息完成的数据库检查，重复消费保留检查痕迹但不重复关单或释放。 */
    public boolean timeoutFromMessage(long id){boolean completed=timeout(id);if(completed)promotion.systemEvent("BOOKING",id,"MQ_TIMEOUT_CHECK","收到Broker投递，依据数据库当前状态完成超时检查");return completed;}

    /** 已付款租客生成10分钟有效的一次性到场码，仅保存摘要，重复生成会使旧码失效。 */
    public Code code(long id,BusinessActor actor){
        Row booking=locked(id);tenant(booking,actor);if(!booking.text("status").equals("PAID"))throw conflict("只有已付款预约可以核验");
        byte[] bytes=new byte[16];new SecureRandom().nextBytes(bytes);String value=HexFormat.of().formatHex(bytes);
        Instant issued = Instant.now();
        Instant deadline = issued.plus(Duration.ofMinutes(10));
        db.update("UPDATE booking SET arrival_code_hash=?,code_expires_at=? WHERE id=?",digest(value),Timestamp.from(deadline),id);
        return new Code(value, deadline, issued);
    }

    /** 对应房东核验有效到场码，超出自动核验时间窗须人工处理，不自动判爽约。 */
    public Booking verify(long id,Verify input,BusinessActor actor){
        Row booking=locked(id);owner(booking,actor);if(booking.text("status").equals("ARRIVED"))return view(booking,actor);version(booking,input.version());
        Instant now=Instant.now();if(!booking.text("status").equals("PAID") || booking.time("code_expires_at")==null || expired(booking.time("code_expires_at"),now) || !MessageDigest.isEqual(digest(input.code()).getBytes(StandardCharsets.US_ASCII),Objects.toString(booking.text("arrival_code_hash"),"").getBytes(StandardCharsets.US_ASCII)))throw conflict("核验码不存在、已过期或不匹配");
        if(now.isBefore(booking.time("starts_at").minus(Duration.ofMinutes(15))) || now.isAfter(booking.time("starts_at").plus(Duration.ofMinutes(30))))throw conflict("不在常规核验时间窗，请提交说明由管理员核查");
        arrive(booking);event(actor,id,"VERIFY_ARRIVAL","一次性核验码通过");return view(row(id),actor);
    }

    /** 租客明确不租时立即退款，成立的有效到场及其奖励保持独立。 */
    public Booking notRenting(long id,Action input,BusinessActor actor){
        Row booking=locked(id);
        tenant(booking,actor);
        if(!booking.text("status").equals("ARRIVED"))throw conflict("尚未核实有效到场");
        version(booking,input.version());
        if(deposit.dispose(id,"REFUNDED","有效到场后明确不租"))event(actor,id,"NOT_RENTING",input.reason());
        return view(row(id),actor);
    }

    /** 当事人提出到场说明或争议，房东疑似爽约申报须经过30分钟宽限，绝不自动转付预约款。 */
    public Booking explain(long id,Action input,BusinessActor actor){
        Row booking=locked(id);participant(booking,actor);version(booking,input.version());if(!Set.of("PAID","REVIEW","ARRIVED").contains(booking.text("status")))throw conflict("当前预约不能提交说明");
        boolean noShowReport=actor.userId()==booking.number("owner_user_id") && booking.time("arrived_at")==null;
        if(noShowReport && Instant.now().isBefore(booking.time("starts_at").plus(Duration.ofMinutes(30))))throw conflict("迟到宽限期尚未结束");
        // 到场争议会同时冻结未结算的奖励。逐笔留痕，防止旧审核页面覆盖新一轮异议。
        if ("ARRIVED".equals(booking.text("status"))) {
            for (Row reward : db.list("SELECT id FROM reward_claim WHERE booking_id=? AND status='WAITING' ORDER BY id FOR UPDATE", id)) {
                long rewardId = reward.number("id");
                promotion.requireUnsettled(rewardId);
                db.update("UPDATE reward_claim SET status='DISPUTED',reason=? WHERE id=?", input.reason(), rewardId);
                promotion.event(actor, "REWARD", rewardId, "DISPUTE", input.reason());
            }
        }
        invalidateReschedule(id);
        db.update("UPDATE booking SET status='REVIEW',review_reason=?,no_show_reported_at=CASE WHEN ? THEN COALESCE(no_show_reported_at,CURRENT_TIMESTAMP(3)) ELSE no_show_reported_at END,version=version+1 WHERE id=?",input.reason(),noShowReport,id);event(actor,id,"EXPLANATION",input.reason());return view(row(id),actor);
    }

    /** 管理员核查双方说明后判断有效到场、退款或无故爽约，48小时说明期内不能判定爽约。 */
    @Transactional(propagation=Propagation.NEVER)
    public Booking review(long id,Review input,BusinessActor actor){
        actor.require("ADMIN");
        directory.owners(List.of(actor.userId()));
        directory.files(actor.userId(),input.evidenceFileIds());
        return coordination.transaction(()->reviewLocal(id,input,actor));
    }
    private Booking reviewLocal(long id,Review input,BusinessActor actor){
        actor.require("ADMIN");
        Row booking = locked(id);
        requireIndependentReviewer(booking, actor);
        version(booking, input.version());
        if(!booking.text("status").equals("REVIEW"))throw conflict("预约不在核查中");
        if(new HashSet<>(input.evidenceFileIds()).size()!=input.evidenceFileIds().size())throw bad("核查凭证不能重复");
        if(input.outcome().equals("ARRIVED")){if(booking.time("arrived_at")==null)arrive(booking);else db.update("UPDATE booking SET status='ARRIVED',version=version+1 WHERE id=?",id);}
        else if(input.outcome().equals("REFUND")){if(booking.time("arrived_at")!=null){deposit.dispose(id,"REFUNDED","到场争议核查退款");db.update("UPDATE booking SET status='ARRIVED',version=version+1 WHERE id=?",id);}else{release(booking,"人工核查退款");deposit.dispose(id,"REFUNDED","人工核查全退");db.update("UPDATE booking SET status='CANCELLED',version=version+1 WHERE id=?",id);}}
        else if(input.outcome().equals("NO_SHOW")) {
            if(booking.time("arrived_at")!=null || Instant.now().isBefore(booking.time("starts_at").plus(Duration.ofMinutes(30)))
                    || booking.time("no_show_reported_at")==null || db.count((db.postgres() ? """
                      SELECT COUNT(*) FROM notice_seen v JOIN operation_event a ON a.id=v.audit_id
                      WHERE a.subject_type='BOOKING' AND a.subject_id=? AND a.action='EXPLANATION'
                        AND a.actor_user_id=? AND v.recipient=? AND v.visible_at>=?
                        AND v.visible_at<=statement_timestamp()-interval '48 hour'
                      """ : """
                      SELECT COUNT(*) FROM notice_seen v JOIN operation_event a ON a.id=v.audit_id
                      WHERE a.subject_type='BOOKING' AND a.subject_id=? AND a.action='EXPLANATION'
                        AND a.actor_user_id=? AND v.recipient=? AND v.visible_at>=?
                        AND v.visible_at<=CURRENT_TIMESTAMP(3)-INTERVAL 48 HOUR
                      """),id,booking.number("owner_user_id"),booking.number("tenant_user_id"),
                        Timestamp.from(booking.time("no_show_reported_at")))==0)
                throw conflict("有效到场不能判爽约，且须保留48小时说明期");
            if(input.evidenceFileIds().isEmpty())throw conflict("仅无扫码或未回复不能判责，须提交管理员独立核查凭证");
            release(booking,"人工核实无故爽约");
            deposit.dispose(id,"COMPENSATED","人工核实无故爽约，全额补偿房东");
            db.update("UPDATE booking SET status='NO_SHOW',version=version+1 WHERE id=?",id);
        } else throw bad("请选择有效的核查结论");
        db.update("UPDATE booking SET review_reason=? WHERE id=?",input.reason(),id);
        String evidence="，独立核查凭证："+input.evidenceFileIds();
        String detail=input.reason()+evidence;
        if(detail.length()>1000) detail="完整核查意见见预约记录"+evidence;
        event(actor,id,"REVIEW_"+input.outcome(),detail);
        return view(row(id),actor);
    }

    /** 与首租付款按相同顺序持锁，只处理仍托管的预约款。 */
    public void refundDue(long id) {
        Row booking = locked(id);
        if (!"ARRIVED".equals(booking.text("status"))
                || !expired(booking.time("arrived_at").plus(Duration.ofDays(7)), Instant.now())) return;
        if (db.count("SELECT COUNT(*) FROM lease_intent WHERE booking_id=? AND status='ACTIVE'",id) != 0) return;
        Row payment = db.one("SELECT status FROM booking_payment WHERE booking_id=? FOR UPDATE", id);
        if (payment != null && "PAID".equals(payment.text("status"))) {
            deposit.dispose(id, "REFUNDED", "有效到场7天未完成成交确认");
        }
    }

    /** 读取当事人、固定创作者或管理员有权查看的预约。 */
    @Transactional(readOnly=true)
    public Booking detail(long id,BusinessActor actor){Row booking=row(id);access(booking,actor);return view(booking,actor);}

    /** 房东工作台只显示本人接待的预约，即使同一账号另有租客或管理员身份。 */
    @Transactional(readOnly = true)
    public Booking ownerDetail(long id, BusinessActor actor) {
        actor.require("OWNER");
        Row row = db.one(BOOKING_VIEW+" WHERE b.id=? AND b.owner_user_id=?", id, actor.userId());
        if (row == null) throw missing();
        return view(row, actor);
    }

    /** 分页读取本人参与预约，管理员另可查询全部业务。 */
    @Transactional(readOnly=true)
    public PageResult<Booking> list(BusinessActor actor,int page,int size){
        if(actor.roles().contains("ROLE_ADMIN"))return page(actor,page,size,"");
        return page(actor,page,size," WHERE b.tenant_user_id=? OR b.owner_user_id=? OR "+(db.postgres() ? CREATOR_ID_PG : CREATOR_ID)+"=?",
                actor.userId(),actor.userId(),actor.userId());
    }

    /** 管理员按预约编号和状态筛选，同时标注当前审核人的回避关系。 */
    @Transactional(readOnly=true)
    public PageResult<Booking> reviewQueue(BusinessActor actor, Long id, String status, int page, int size) {
        var filter = ReviewQueue.BOOKINGS.filter(actor, id, status);
        return page(actor, page, size, filter.sql(), filter.values());
    }

    private static final String CREATOR_ID = "COALESCE(JSON_EXTRACT(b.source_json,'$.creatorUserId'),JSON_EXTRACT(b.source_json,'$.promoterUserId'))";
    private static final String CREATOR_ID_PG = "COALESCE(CAST(b.source_json->>'creatorUserId' AS bigint),CAST(b.source_json->>'promoterUserId' AS bigint))";

    /** 管理队列在明细查询内按主键联查产权人，个人列表沿用普通查询。 */
    private PageResult<Booking> page(BusinessActor actor,int page,int size,String filter,Object... params) {
        PageResult.validate(page,size);
        boolean review = actor.roles().contains("ROLE_ADMIN");
        var args=new ArrayList<>(Arrays.asList(params));
        if (review) args.addFirst(actor.userId());
        args.add(size);
        args.add((page-1)*size);
        var items=db.list((review ? BOOKING_REVIEW : BOOKING_VIEW)+filter+" ORDER BY b.id DESC LIMIT ? OFFSET ?",args.toArray())
                .stream().map(r->view(r,actor)).toList();
        return new PageResult<>(items,page,size,db.count("SELECT COUNT(*) FROM booking b"+filter,params));
    }

    /** 用户端按本人参与身份分页，工作台视角不会扩大权限，管理员业务账号也仅返回本人记录。 */
    @Transactional(readOnly=true)
    public PageResult<Booking> personalList(BusinessActor actor,String perspective,int page,int size){
        PageResult.validate(page,size);
        String column=switch(perspective){
            case "tenant"->"b.tenant_user_id";
            case "owner"->{actor.require("OWNER");yield "b.owner_user_id";}
            case "creator"->{actor.require("CREATOR");yield (db.postgres() ? CREATOR_ID_PG : CREATOR_ID);}
            default->throw bad("业务视角不合法");
        };
        return page(new BusinessActor(actor.userId(),Set.of()),page,size," WHERE "+column+"=?",actor.userId());
    }

    /** 按看房当地自然月一次读取租客全部预约和预约款，不受通用列表分页影响。 */
    @Transactional(readOnly = true)
    public List<Booking> calendar(BusinessActor actor, String month) {
        YearMonth selected;
        try {
            selected = YearMonth.parse(month);
        } catch (java.time.format.DateTimeParseException invalidMonth) {
            throw bad("请使用 yyyy-MM 格式的月份");
        }
        if (selected.getYear() < 1000 || selected.getYear() > 9998) throw bad("月份超出范围");
        var start = selected.atDay(1).atStartOfDay(CALENDAR_ZONE).toInstant();
        var end = selected.plusMonths(1).atDay(1).atStartOfDay(CALENDAR_ZONE).toInstant();
        var tenant=new BusinessActor(actor.userId(),Set.of("ROLE_TENANT"));
        return db.list(BOOKING_VIEW+"""
                WHERE b.tenant_user_id=? AND b.starts_at>=? AND b.starts_at<?
                ORDER BY b.starts_at,b.id
                """, actor.userId(), Timestamp.from(start), Timestamp.from(end)).stream()
                .map(row -> view(row,tenant))
                .toList();
    }

    /** 匿名查询已上架房源中各出租对象当前是否出租，不泄漏租客或成交材料。 */
    @Transactional(propagation=Propagation.NEVER)
    public List<Availability> availability(long propertyId){
        var home=directory.home(propertyId);
        List<Availability> result=new ArrayList<>();
        for(var unit:json.readTree(home.snapshot()).path("units")){
            long id=unit.path("id").asLong();
            result.add(new Availability(id,home.occupied().contains(id)?"RENTED":"AVAILABLE"));
        }
        return result;
    }

    /** 取得预约锁前先锁房源主记录，供成交服务复用一致的跨模块锁顺序。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public Row locked(long id){
        Row found=db.one("SELECT unit_id FROM booking WHERE id=?",id);
        if(found==null)throw missing();
        promotion.lockUnit(found.number("unit_id"));
        Row result=db.one("SELECT * FROM booking WHERE id=? FOR UPDATE",id);
        if(result==null)throw missing();
        return result;
    }

    /** 从已保存的JSON读取原推广快照，绝不重新选择预约之后的点击。 */
    public Source source(Row row){return row.text("source_json")==null?null:json.readValue(row.text("source_json"),Source.class);}

    /** 审核时同时核对预约参与账号、固定推广来源和预约当时的产权人。回避校验不授予任何参与方权限。 */
    public void requireIndependentReviewer(Row row, BusinessActor actor) {
        actor.require("ADMIN");
        if (involved(row, source(row), actor.userId()) || promotion.self(row, actor.userId())) {
            throw forbidden();
        }
    }

    /** 命令和队列共用参与账号判断，来源以预约或意向保存的快照为准。 */
    private boolean involved(Row row, Source original, long reviewer) {
        return reviewer == row.number("tenant_user_id") || reviewer == row.number("owner_user_id")
                || (original != null && reviewer == original.creatorUserId());
    }

    /** 仅供已联查产权人关系的预约、意向和工单管理队列使用。写入时仍须在锁内独立复核。 */
    public boolean reviewBlocked(Row row, Source original, long reviewer) {
        return involved(row, original, reviewer) || row.number("reviewer_owns") != 0;
    }

    /** 校验行版本，避免陈旧页面推动新的业务状态。 */
    public void version(Row row,long version){if(row.number("version")!=version)throw conflict("数据已变化，请刷新");}

    /** 核实当前用户为原预约的房东。 */
    public void owner(Row row,BusinessActor actor){actor.require("OWNER");if(row.number("owner_user_id")!=actor.userId())throw missing();}

    /** 核实当前用户为原预约的租客。 */
    public void tenant(Row row,BusinessActor actor){if(row.number("tenant_user_id")!=actor.userId())throw missing();}

    /** 核实当前用户属于预约双方，创作者无权替双方确认到场。 */
    public void participant(Row row,BusinessActor actor){if(row.number("tenant_user_id")!=actor.userId() && row.number("owner_user_id")!=actor.userId())throw missing();}

    /** 到场成立时锁稳定产权人维度，保存滚动窗口并创建独立48小时待结算奖励。 */
    private void arrive(Row booking){
        long id=booking.number("id");
        Instant now=Instant.now();
        promotion.lock("OWNERSHIP",booking.number("verified_owner_id"));
        Row window=db.one("SELECT * FROM attendance_window WHERE tenant_user_id=? AND verified_owner_id=? FOR UPDATE",booking.number("tenant_user_id"),booking.number("verified_owner_id"));
        boolean first=window==null || !now.isBefore(window.time("window_started_at").plus(Duration.ofDays(30)));
        if(first)db.update((db.postgres()
                ? "INSERT INTO attendance_window(tenant_user_id,verified_owner_id,window_started_at,first_booking_id) VALUES(?,?,?,?) ON CONFLICT(tenant_user_id,verified_owner_id) DO UPDATE SET window_started_at=EXCLUDED.window_started_at,first_booking_id=EXCLUDED.first_booking_id"
                : "INSERT INTO attendance_window(tenant_user_id,verified_owner_id,window_started_at,first_booking_id) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE window_started_at=VALUES(window_started_at),first_booking_id=VALUES(first_booking_id)"),booking.number("tenant_user_id"),booking.number("verified_owner_id"),Timestamp.from(now),id);
        Source source=source(booking);
        if(first && source!=null && source.arrivalFen()>0 && booking.nullable("arrival_reservation_id")!=null){
            long amount = source.arrivalFen();
            Instant eligibleAt = now.plus(Duration.ofHours(48)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
            long reward = db.insert("INSERT INTO reward_claim(booking_id,kind,owner_user_id,creator_user_id,reservation_id,gross_fen,fee_fen,net_fen,eligible_at) VALUES(?,'ARRIVAL_REWARD',?,?,?,?,?,?,?)",
                    id,booking.number("owner_user_id"),source.creatorUserId(),booking.number("arrival_reservation_id"),
                    amount,fee(amount),amount-fee(amount),Timestamp.from(eligibleAt));
            events.publishEvent(new WorkflowDeadline(WorkflowDeadline.Kind.REWARD_DUE, reward, eligibleAt));
        }
        else release(booking,"同租客同产权人30天内到场不重复计奖");
        invalidateReschedule(id);
        db.update("UPDATE booking SET status='ARRIVED',arrived_at=?,arrival_code_hash=NULL,code_expires_at=NULL,version=version+1 WHERE id=?",Timestamp.from(now),id);
    }

    /** 对不存在奖励条件的预约释放原到场预算，重复关闭由原预留幂等保护。 */
    private void release(Row booking,String reason){if(booking.nullable("arrival_reservation_id")!=null)wallet.release(booking.number("owner_user_id"),booking.number("arrival_reservation_id"),reason);}
    /** 读取内部预约记录，缺失统一返回不可访问。 */
    private Row row(long id){Row row=db.one(BOOKING_VIEW+" WHERE b.id=?",id);if(row==null)throw missing();return row;}
    /** 校验只读权限，固定来源创作者只能查看业务摘要。 */
    private void access(Row row,BusinessActor actor){Source source=source(row);if(!actor.roles().contains("ROLE_ADMIN") && actor.userId()!=row.number("owner_user_id") && actor.userId()!=row.number("tenant_user_id") && (source==null || source.creatorUserId()!=actor.userId()))throw missing();}
    /** 组装预约摘要，只有已付款租客、原房东和管理员可查看预约历史详细地址。 */
    private Booking view(Row row, BusinessActor actor) {
        if(!row.values().containsKey("payment_status"))row=row(row.number("id"));
        String paymentStatus=row.text("payment_status");
        Long amount=row.nullable("deposit_fen");
        boolean privileged=actor.roles().contains("ROLE_ADMIN") || actor.userId()==row.number("owner_user_id");
        boolean tenant=actor.userId()==row.number("tenant_user_id");
        boolean address=privileged || (tenant && paymentStatus!=null);
        ProposedTime proposed=null;
        if((privileged || tenant) && row.nullable("proposed_by_user_id")!=null
                && BookingRescheduleService.canDisplay(row,paymentClock.instant())) {
            proposed=new ProposedTime(row.number("proposed_by_user_id"),row.time("proposed_at"),row.text("reschedule_reason"));
        }
        var snapshot = json.readTree(row.text("property_snapshot_json"));
        var home = OrderHome.from(snapshot, row.number("unit_id"));
        Instant deadline = row.time("payment_deadline");
        Source original = source(row);
        Boolean blocked = row.values().containsKey("reviewer_owns") ? reviewBlocked(row, original, actor.userId()) : null;
        return new Booking(row.number("id"), row.number("unit_id"), row.number("property_id"), row.number("tenant_user_id"),
                row.number("owner_user_id"), home.title(), address ? snapshot.path("input").path("address").asString("") : null,
                row.time("starts_at"), row.text("status"), row.number("version"), original, row.nullable("arrival_reservation_id"),
                deadline, paymentStatus == null ? "NONE" : paymentStatus, row.time("arrived_at"),
                privileged || tenant ? row.text("review_reason") : "",
                row.time("created_at"), home.community(), home.unitName(), home.city(), home.district(), home.coverFileId(),
                amount == null ? DepositService.AMOUNT_FEN : amount, deadline == null ? null : deadline.minus(PAYMENT_WINDOW),
                proposed, actor.roles().contains("ROLE_ADMIN") ? row.time("no_show_reported_at") : null,
                privileged ? row.text("release_status") : null, blocked);
    }
    /** 使用与用户角色无关的内部系统身份记录自动操作，数据库不冒用真实用户ID。 */
    private BusinessActor system(Row row){return new BusinessActor(0,Set.of("SYSTEM"));}
    /** 记录与预约状态同事务提交的操作依据。 */
    private void event(BusinessActor actor,long id,String action,String detail){
        promotion.event(actor,"BOOKING",id,action,detail);
        if(!action.equals("CREATE"))promotion.bookingProtection(id);
    }
    /** 对高熵一次性码计算摘要，避免数据库泄漏时直接得到可用码。 */
    private String digest(String code){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
