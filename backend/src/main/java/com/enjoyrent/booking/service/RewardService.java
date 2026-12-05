package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.mq.WorkflowDeadline;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.wallet.service.WalletLedgerService;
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
    private final WalletLedgerService wallet;
    private final PromotionService promotion;
    @Autowired private ApplicationEventPublisher events = event -> {};
    /** 到期补查触发模拟结算，持预约与奖励锁后重查状态，争议奖励不会自动解冻。 */
    public void settle(long id) { settle(id, null); }

    public boolean settle(long id, Instant expectedAt) {
        Row row = locked(id);
        Instant eligibleAt = row.time("eligible_at");
        if (!"WAITING".equals(row.text("status")) || (expectedAt != null && !expectedAt.equals(eligibleAt))) return true;
        if (!expired(eligibleAt, Instant.now())) return false;
        wallet.settle(row.number("owner_user_id"), row.number("creator_user_id"), row.number("reservation_id"),
                row.number("gross_fen"), row.number("fee_fen"), "REWARD_" + id);
        db.update("UPDATE reward_claim SET status='SETTLED',settled_at=UTC_TIMESTAMP(3) WHERE id=?", id);
        promotion.systemEvent("REWARD", id, "SETTLE", "48小时异议期结束，已模拟结算");
        return true;
    }
    /** 奖励关联方在结算前提出异议，已经结算的奖励转运营申诉处理。 */
    public void dispute(long id,String reason,BusinessActor actor){Row row=locked(id);access(row,actor);if(!Set.of("WAITING","DISPUTED").contains(row.text("status")))throw conflict("奖励已经处理，请提交运营申诉");db.update("UPDATE reward_claim SET status='DISPUTED',reason=? WHERE id=?",reason,id);promotion.event(actor,"REWARD",id,"DISPUTE",reason);}
    /** 无利益关系的管理员核实奖励争议，通过后重新给足48小时异议期，拒绝则释放完整预留。 */
    public void review(long id,boolean approve,String reason,BusinessActor actor) {
        actor.require("ADMIN");
        Row row=locked(id);
        Row booking=bookings.locked(row.number("booking_id"));
        if(actor.userId()==row.number("owner_user_id") || actor.userId()==row.number("creator_user_id") || actor.userId()==booking.number("tenant_user_id"))throw forbidden();
        if(!row.text("status").equals("DISPUTED"))throw conflict("奖励不在争议中");
        if (approve) {
            db.update("UPDATE reward_claim SET status='WAITING',reason=?,eligible_at=UTC_TIMESTAMP(3)+INTERVAL 48 HOUR WHERE id=?", reason, id);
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
    public PageResult<Reward> list(BusinessActor actor,int page,int size){PageResult.validate(page,size);boolean admin=actor.roles().contains("ROLE_ADMIN");String filter=admin?" FROM reward_claim":" FROM reward_claim WHERE owner_user_id=? OR creator_user_id=?";Object[] params=admin?new Object[]{}:new Object[]{actor.userId(),actor.userId()};var args=new ArrayList<>(Arrays.asList(params));args.add(size);args.add((page-1)*size);return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(this::view).toList(),page,size,db.count("SELECT COUNT(*)"+filter,params));}

    /** 用户端只分页读取本人指定身份的业务，不沿用管理员的全局队列视角。 */
    @Transactional(readOnly=true)
    public PageResult<Reward> personalList(BusinessActor actor,String perspective,int page,int size){PageResult.validate(page,size);String column=switch(perspective){case "owner"->"owner_user_id";case "creator"->"creator_user_id";default->throw bad("业务视角不合法");};if(perspective.equals("owner"))actor.require("OWNER");if(perspective.equals("creator"))actor.require("CREATOR");String filter=" FROM reward_claim WHERE "+column+"=?";Object[] params=new Object[]{actor.userId()};var args=new ArrayList<>(Arrays.asList(params));args.add(size);args.add((page-1)*size);return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(this::view).toList(),page,size,db.count("SELECT COUNT(*)"+filter,params));}

    /** 按奖励编号与出资房东读取通知对应记录，避免双角色账号误入受益方视图。 */
    @Transactional(readOnly = true)
    public Reward ownerDetail(long id, BusinessActor actor) {
        actor.require("OWNER");
        Row row = db.one("SELECT * FROM reward_claim WHERE id=? AND owner_user_id=?", id, actor.userId());
        if (row == null) throw missing();
        return view(row);
    }

    /** 构建列表和单笔详情共用的金额、结算与冲正状态。 */
    private Reward view(Row row) {
        return new Reward(row.number("id"), row.number("booking_id"), row.nullable("intent_id"), row.text("kind"),
                row.number("owner_user_id"), row.number("creator_user_id"), row.number("gross_fen"),
                row.number("fee_fen"), row.number("net_fen"), row.text("status"), row.time("eligible_at"),
                row.text("reason"), db.count("SELECT COUNT(*) FROM reward_reversal WHERE reward_id=?", row.number("id")) > 0);
    }

    /** 管理员有依据地冲正完整已结算奖励，以新增独立流水和处理记录追溯，不自动因解约触发。 */
    public void reverse(long id,String reason,BusinessActor actor){
        actor.require("ADMIN");Row row=locked(id);Row booking=bookings.locked(row.number("booking_id"));
        if(actor.userId()==row.number("owner_user_id") || actor.userId()==row.number("creator_user_id") || actor.userId()==booking.number("tenant_user_id"))throw forbidden();
        if(!row.text("status").equals("SETTLED"))throw conflict("只有已结算奖励可以冲正");
        if(db.count("SELECT COUNT(*) FROM reward_reversal WHERE reward_id=?",id)>0)return;
        if(db.count("SELECT COUNT(*) FROM support_case WHERE subject_type='REWARD' AND subject_id=? AND status='CLOSED'",id)==0)throw conflict("请先完成该奖励的独立运营申诉核查");
        wallet.reverseReward(row.number("owner_user_id"),row.number("creator_user_id"),row.number("gross_fen"),row.number("fee_fen"),"REVERSE_"+id);
        db.update("INSERT INTO reward_reversal(reward_id,reviewer_user_id,reason) VALUES(?,?,?)",id,actor.userId(),reason);promotion.event(actor,"REWARD",id,"REVERSE",reason);
    }

    /** 按房源、预约、奖励顺序获取业务锁。 */
    private Row locked(long id){Row found=db.one("SELECT booking_id FROM reward_claim WHERE id=?",id);if(found==null)throw missing();bookings.locked(found.number("booking_id"));Row row=db.one("SELECT * FROM reward_claim WHERE id=? FOR UPDATE",id);if(row==null)throw missing();return row;}
    /** 核实申请者为奖励支付方、受益方、原租客或管理员。 */
    private void access(Row row,BusinessActor actor){Row booking=bookings.locked(row.number("booking_id"));if(!actor.roles().contains("ROLE_ADMIN") && actor.userId()!=row.number("owner_user_id") && actor.userId()!=row.number("creator_user_id") && actor.userId()!=booking.number("tenant_user_id"))throw missing();}
}
