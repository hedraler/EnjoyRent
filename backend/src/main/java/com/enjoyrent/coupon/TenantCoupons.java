package com.enjoyrent.coupon;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;
import static com.enjoyrent.coupon.Coupons.*;

/** 房源领券、本人领取结果、券包与账单候选。发券后直接读持久结果，付款无需连接 Redis。 */
@Service
@RequiredArgsConstructor
public class TenantCoupons {
    private final BusinessStore db;
    private final CouponStream stream;
    private static final String STATE="CASE WHEN u.used_at IS NOT NULL THEN 'USED' WHEN u.use_until<=UTC_TIMESTAMP(3) THEN 'EXPIRED' ELSE 'AVAILABLE' END";
    private static final String TICKETS="SELECT u.*,a.username owner_name,"+STATE+" coupon_status FROM user_coupon u JOIN app_user a ON a.id=u.owner_user_id ";

    /** 仅对公开房源列出其发行房东的活动，已提交的请求可以在刷新后继续查询。 */
    public List<Offer> offers(long property,BusinessActor actor) {
        var owner=db.one("SELECT owner_user_id FROM rental_property WHERE id=? AND status='APPROVED' AND published=1",property);
        if(owner==null) throw missing();
        long tenant=actor==null?0:actor.userId();
        var rows=db.list("""
                SELECT c.*, (SELECT q.claim_id FROM coupon_claim q WHERE q.campaign_id=c.id AND q.tenant_user_id=?
                    ORDER BY (q.status='SUCCESS') DESC,q.accepted_at DESC LIMIT 1) final_claim,
                    EXISTS(SELECT 1 FROM user_coupon u WHERE u.campaign_id=c.id AND u.tenant_user_id=?) has_ticket
                FROM coupon_campaign c WHERE c.owner_user_id=? AND c.status='OPEN' AND c.claim_end>UTC_TIMESTAMP(3)
                ORDER BY c.claim_end,c.id
                """,tenant,tenant,owner.number("owner_user_id"));
        var result=new ArrayList<Offer>();
        for(var r:rows) {
            long id=r.number("id");String claim=r.text("final_claim"),state;
            if(r.number("has_ticket")==1) state="CLAIMED";
            else if(claim!=null) state="FAILED";
            else {
                try {
                    claim=tenant>0?stream.prior(id,tenant):null;
                    state=claim!=null?"PROCESSING":stream.gate(id,"state");
                } catch(DataAccessException e) {state="PAUSED";}
            }
            result.add(new Offer(id,r.text("name"),r.number("threshold_fen"),r.number("discount_fen"),
                    r.time("claim_start"),r.time("claim_end"),r.time("use_until"),state,claim));
        }
        return result;
    }

    /** 此入口只报告受理状态。重复点击返回同一领取编号。 */
    public Result claim(long campaign,BusinessActor actor) {
        actor.require("TENANT");
        String answer;
        try {answer=stream.gate(campaign,"admit",actor.userId(),UUID.randomUUID(),campaign);}
        catch(DataAccessException e) {answer="PAUSED";}
        if("PAUSED".equals(answer)) {
            // Redis 不完整时仍可找回本人的持久结果，绝不从接口重新预热库存。
            var old=db.one("SELECT claim_id FROM coupon_claim WHERE campaign_id=? AND tenant_user_id=? ORDER BY (status='SUCCESS') DESC,accepted_at DESC LIMIT 1",campaign,actor.userId());
            if(old!=null) answer=old.text("claim_id");else throw CouponStream.unavailable();
        }
        return switch(answer) {
            case "SOLD_OUT","ENDED","UPCOMING" -> new Result(null,answer,null,null);
            default -> new Result(UUID.fromString(answer).toString(),"PROCESSING",null,null);
        };
    }

    /** 先按当前租客查数据库，仅当尚未提交时才查其受理映射。 */
    public Result result(long campaign,UUID id,BusinessActor actor) {
        actor.require("TENANT");String claim=id.toString();
        var r=db.one("SELECT status,coupon_id,reason FROM coupon_claim WHERE campaign_id=? AND tenant_user_id=? AND claim_id=?",campaign,actor.userId(),claim);
        if(r!=null) return new Result(claim,r.text("status"),r.nullable("coupon_id"),r.text("reason"));
        try {
            String prior=stream.prior(campaign,actor.userId());
            if(claim.equals(prior)) return new Result(claim,"PROCESSING",null,null);
            if(prior==null && "PAUSED".equals(stream.gate(campaign,"state"))) throw CouponStream.unavailable();
        } catch(DataAccessException e) {throw CouponStream.unavailable();}
        throw missing();
    }

    /** 按当前时间和核销时间区分可用、已用与过期状态。 */
    public PageResult<Ticket> wallet(BusinessActor actor,String state,int page,int size) {
        actor.require("TENANT");PageResult.validate(page,size);
        if(!Set.of("ALL","AVAILABLE","USED","EXPIRED").contains(state)) throw bad("无效的优惠券状态");
        String where=" WHERE u.tenant_user_id=?"+(state.equals("ALL")?"":" AND ("+STATE+")=?");
        var args=new ArrayList<Object>();args.add(actor.userId());if(!state.equals("ALL")) args.add(state);
        long count=db.count("SELECT COUNT(*) FROM user_coupon u"+where,args.toArray());args.add(size);args.add((page-1)*size);
        return new PageResult<>(db.list(TICKETS+where+" ORDER BY u.id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(Ticket::of).toList(),page,size,count);
    }

    /** 只列出当前付款人自己持有、发行房东一致且原额达到门槛的可用券。 */
    public List<Ticket> forBill(long bill,BusinessActor actor) {
        actor.require("TENANT");
        var r=db.one("""
                SELECT b.period_no,b.amount_fen,b.status,c.owner_user_id,c.status contract_status,i.status intent_status,
                  (c.deadline>UTC_TIMESTAMP(3)) in_time,
                  EXISTS(SELECT 1 FROM booking_payment p WHERE p.booking_id=i.booking_id AND p.status='PAID') credit
                FROM rent_bill b JOIN lease_contract c ON c.id=b.contract_id JOIN lease_intent i ON i.id=c.intent_id
                WHERE b.id=? AND c.tenant_user_id=?
                """,bill,actor.userId());
        if(r==null) throw missing();
        if(r.number("period_no")!=1 || !"PENDING".equals(r.text("status")) || !"SIGNED".equals(r.text("contract_status"))
                || !"DRAFT".equals(r.text("intent_status")) || r.number("in_time")==0
                || (r.number("credit")==1 && r.number("amount_fen")<=com.enjoyrent.booking.service.DepositService.AMOUNT_FEN))
            return List.of();
        return db.list(TICKETS+" WHERE u.tenant_user_id=? AND u.owner_user_id=? AND u.used_at IS NULL AND u.use_until>UTC_TIMESTAMP(3) AND u.threshold_fen<=? ORDER BY u.discount_fen DESC,u.use_until,u.id",
                actor.userId(),r.number("owner_user_id"),r.number("amount_fen")).stream().map(Ticket::of).toList();
    }
}
