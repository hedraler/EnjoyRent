package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.mq.WorkflowDeadline;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.ReviewQueue;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.booking.service.TradeFacts;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.Instant;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 到场与成交奖励服务，负责48小时异议期、争议冻结及模拟结算。两种奖励独立按完整快照计算，每笔结算与原预留、接收方余额和平台费用在同一事务提交。 */
@Service @RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class RewardService {
    private final BusinessStore db;
    private final BookingService bookings;
    private final FundsJobs wallet;
    private final TradeFacts promotion;
    private final TradeDirectory directory;
    private final TradeReservations coordination;
    @Autowired private ApplicationEventPublisher events = event -> {};
    /** 到期补查触发模拟结算，持预约与奖励锁后重查状态，争议奖励不会自动解冻。 */
    public void settle(long id) { settle(id, null); }

    /** 同时核实本次消息记录的截止时间，重审前的旧通知不能提前结算新的异议期。 */
    public boolean settle(long id, Instant expectedAt) {
        Row row = locked(id);
        Instant eligibleAt = row.time("eligible_at");
        if (!"WAITING".equals(row.text("status")) || (expectedAt != null && !expectedAt.equals(eligibleAt))) return true;
        if (!expired(eligibleAt, Instant.now())) return false;
        wallet.queue(row,false,null,null);
        return true;
    }
    /** 奖励关联方在结算前提出异议，已经结算的奖励转运营申诉处理。 */
    public void dispute(long id, Action input, BusinessActor actor) {
        String reason = input.reason().strip();
        Row row=locked(id);
        if(!actor.roles().contains("ROLE_ADMIN") && !participant(row,actor))throw missing();
        promotion.requireUnsettled(id);
        if(!Set.of("WAITING","DISPUTED").contains(row.text("status")))throw conflict("奖励已经处理，请提交运营申诉");
        if("DISPUTED".equals(row.text("status")) && reason.equals(row.text("reason"))) {
            var latest=db.one("""
                    SELECT actor_user_id FROM operation_event WHERE subject_type='REWARD' AND subject_id=?
                    AND action='DISPUTE' ORDER BY id DESC LIMIT 1
                    """,id);
            if(latest!=null && Objects.equals(latest.nullable("actor_user_id"),actor.userId()))return;
        }
        bookings.version(row, input.version());
        db.update("UPDATE reward_claim SET status='DISPUTED',reason=? WHERE id=?",reason,id);
        promotion.event(actor,"REWARD",id,"DISPUTE",reason);
    }
    /** 无利益关系的管理员核实奖励争议，通过后重新给足48小时异议期，拒绝则释放完整预留。 */
    @Transactional(propagation=Propagation.NEVER)
    public void review(long id,Decision input,BusinessActor actor){
        actor.require("ADMIN");
        directory.owners(List.of(actor.userId()));
        coordination.transaction(()->{reviewLocal(id,input,actor);return true;});
    }
    private void reviewLocal(long id, Decision input, BusinessActor actor) {
        actor.require("ADMIN");
        Row row=locked(id);
        requireIndependentReviewer(row, actor);
        if(!row.text("status").equals("DISPUTED"))throw conflict("奖励不在争议中");
        bookings.version(row, input.version());
        boolean approve = input.approve();
        String reason = input.reason();
        if (approve) {
            db.update((db.postgres()
                ? "UPDATE reward_claim SET status='WAITING',reason=?,eligible_at=statement_timestamp()+interval '48 hour' WHERE id=?"
                : "UPDATE reward_claim SET status='WAITING',reason=?,eligible_at=CURRENT_TIMESTAMP(3)+INTERVAL 48 HOUR WHERE id=?"), reason, id);
            Instant eligibleAt = db.one("SELECT eligible_at FROM reward_claim WHERE id=?", id).time("eligible_at");
            events.publishEvent(new WorkflowDeadline(WorkflowDeadline.Kind.REWARD_DUE, id, eligibleAt));
        } else {
            wallet.release(row.number("owner_user_id"),row.number("reservation_id"),"奖励人工核查未通过");
            db.update("UPDATE reward_claim SET status='REJECTED',reason=? WHERE id=?", reason, id);
        }
        promotion.event(actor,"REWARD",id,approve?"APPROVE":"REJECT",reason);
    }
    /** 分页读取本人支付或受益的奖励，管理员可查询完整核对列表。 */
    @Transactional(readOnly=true)
    public PageResult<Reward> list(BusinessActor actor,int page,int size){
        if(actor.roles().contains("ROLE_ADMIN")) return page(page,size,actor.userId(),"");
        return page(page,size,null," WHERE r.owner_user_id=? OR r.creator_user_id=?",actor.userId(),actor.userId());
    }

    /** 原租客以预约为范围读取至多两项奖励，不因兼任管理员或房东扩大范围。 */
    @Transactional(readOnly = true)
    public List<TenantReward> forTenant(long bookingId, BusinessActor actor) {
        if (db.count("SELECT COUNT(*) FROM booking WHERE id=? AND tenant_user_id=?", bookingId, actor.userId()) == 0) {
            throw missing();
        }
        return db.list("SELECT r.id,r.booking_id,r.kind,r.status,r.eligible_at,v.reward_id AS reversed_id,"
                + TradeFacts.REWARD_VERSION + """
                 FROM reward_claim r LEFT JOIN reward_reversal v ON v.reward_id=r.id
                 JOIN booking b ON b.id=r.booking_id WHERE r.booking_id=? AND b.tenant_user_id=? ORDER BY r.id
                """, bookingId, actor.userId()).stream()
                .map(row -> new TenantReward(row.number("id"), row.number("booking_id"), row.text("kind"),
                        row.text("status"), row.time("eligible_at"), row.nullable("reversed_id") != null,
                        row.number("version"))).toList();
    }

    /** 管理审核队列使用当次审核人身份标记需回避的奖励，不向前端暴露原租客资料。 */
    @Transactional(readOnly=true)
    public PageResult<Reward> reviewQueue(BusinessActor actor, Long id, String status, int page, int size) {
        var filter = ReviewQueue.REWARDS.filter(actor, id, status);
        return page(page, size, actor.userId(), filter.sql(), filter.values());
    }

    /** 用户端只分页读取本人指定身份的业务，不沿用管理员的全局队列视角。 */
    @Transactional(readOnly=true)
    public PageResult<Reward> personalList(BusinessActor actor,String perspective,int page,int size){
        String column=switch(perspective){
            case "owner"->{actor.require("OWNER");yield "r.owner_user_id";}
            case "creator"->{actor.require("CREATOR");yield "r.creator_user_id";}
            default->throw bad("业务视角不合法");
        };
        return page(page,size,null," WHERE "+column+"=?",actor.userId());
    }

    private static final String SELECT_REWARD = "SELECT r.*,v.reward_id AS reversed_id," + TradeFacts.REWARD_VERSION;
    private static final String FROM_REWARD = " FROM reward_claim r LEFT JOIN reward_reversal v ON v.reward_id=r.id ";

    /** 本人列表不增加其他角色资料，管理队列在同一查询中核对参与人和已认证产权人。 */
    private PageResult<Reward> page(int page, int size, Long reviewer, String filter, Object... params) {
        PageResult.validate(page,size);
        var args = new ArrayList<>();
        String query = SELECT_REWARD + FROM_REWARD;
        if (reviewer != null) {
            query = SELECT_REWARD + """
                    , (? IN (r.owner_user_id,r.creator_user_id,b.tenant_user_id) OR o.user_id IS NOT NULL) AS review_blocked
                    """ + FROM_REWARD + """
                    JOIN booking b ON b.id=r.booking_id
                    LEFT JOIN trade_owner o ON o.user_id=? AND o.verified_owner_id=b.verified_owner_id
                    """;
            args.add(reviewer);
            args.add(reviewer);
        }
        args.addAll(Arrays.asList(params));
        args.add(size);
        args.add((page-1)*size);
        var items=db.list(query+filter+" ORDER BY r.id DESC LIMIT ? OFFSET ?",args.toArray())
                .stream().map(this::view).toList();
        return new PageResult<>(items,page,size,db.count("SELECT COUNT(*) FROM reward_claim r"+filter,params));
    }

    /** 按奖励编号与出资房东读取通知对应记录，避免双角色账号误入受益方视图。 */
    @Transactional(readOnly = true)
    public Reward ownerDetail(long id, BusinessActor actor) {
        actor.require("OWNER");
        Row row = db.one(SELECT_REWARD + FROM_REWARD + " WHERE r.id=? AND r.owner_user_id=?", id, actor.userId());
        if (row == null) throw missing();
        return view(row);
    }

    /** 构建列表和单笔详情共用的金额、结算与冲正状态。 */
    private Reward view(Row row) {
        return new Reward(row.number("id"), row.number("booking_id"), row.nullable("intent_id"), row.text("kind"),
                row.number("owner_user_id"), row.number("creator_user_id"), row.number("gross_fen"),
                row.number("fee_fen"), row.number("net_fen"), row.text("status"), row.time("eligible_at"),
                row.text("reason"), row.nullable("reversed_id") != null, row.number("version"),
                Objects.equals(row.nullable("review_blocked"), 1L));
    }

    /** 管理员有依据地冲正完整已结算奖励，以新增独立流水和处理记录追溯，不自动因解约触发。 */
    @Transactional(propagation=Propagation.NEVER)
    public void reverse(long id,Decision input,BusinessActor actor){
        actor.require("ADMIN");
        directory.owners(List.of(actor.userId()));
        coordination.transaction(()->{reverseLocal(id,input,actor);return true;});
        wallet.deliver("REVERSE_"+id);
    }
    private void reverseLocal(long id, Decision input, BusinessActor actor) {
        actor.require("ADMIN");
        if (!Boolean.TRUE.equals(input.approve())) {
            throw bad("请明确确认整笔奖励冲正");
        }
        Row row = locked(id);
        requireIndependentReviewer(row, actor);
        if (!row.text("status").equals("SETTLED")) {
            throw conflict("只有已结算奖励可以冲正");
        }
        // 首次成功的回执可能丢失。已冲正的原单不再写入事件、分录或处理人。
        if (db.count("SELECT COUNT(*) FROM reward_reversal WHERE reward_id=?", id) > 0) {
            return;
        }
        bookings.version(row, input.version());
        if (db.count("SELECT COUNT(*) FROM support_case WHERE subject_type='REWARD' AND subject_id=? AND status='CLOSED'", id) == 0) {
            throw conflict("请先完成该奖励的独立运营申诉核查");
        }
        wallet.queue(row,true,actor.userId(),input.reason());
    }

    /** 按房源、预约、奖励顺序获取业务锁。 */
    private Row locked(long id){
        Row found=db.one("SELECT booking_id FROM reward_claim WHERE id=?",id);
        if(found==null)throw missing();
        bookings.locked(found.number("booking_id"));
        Row row=db.one("SELECT r.*,b.tenant_user_id,b.verified_owner_id," + TradeFacts.REWARD_VERSION + """
                 FROM reward_claim r JOIN booking b ON b.id=r.booking_id
                WHERE r.id=? FOR UPDATE
                """,id);
        if(row==null)throw missing();
        return row;
    }

    /** 产权人关联账号参与回避，但不因此获得查看或代表原账号处理奖励的权限。 */
    private void requireIndependentReviewer(Row row, BusinessActor actor) {
        if (participant(row, actor) || promotion.self(row, actor.userId())) throw forbidden();
    }

    /** 只识别参与本次预约和奖励的三个登录账号。 */
    private boolean participant(Row row,BusinessActor actor) {
        return actor.userId()==row.number("owner_user_id") || actor.userId()==row.number("creator_user_id")
                || actor.userId()==row.number("tenant_user_id");
    }
}
