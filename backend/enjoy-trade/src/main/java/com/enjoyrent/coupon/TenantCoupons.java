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
    private final com.enjoyrent.booking.service.TradeDirectory directory;
    private static final String STATE="CASE WHEN u.used_at IS NOT NULL THEN 'USED' WHEN u.use_until<=CURRENT_TIMESTAMP(3) THEN 'EXPIRED' ELSE 'AVAILABLE' END";
    private static final String TICKETS="SELECT u.*,paid.bill_id,bill.contract_id,COALESCE(NULLIF(a.display_name,''),a.username) owner_name,"+STATE+" coupon_status FROM user_coupon u JOIN trade_party a ON a.id=u.owner_user_id LEFT JOIN rent_payment paid ON paid.coupon_id=u.id LEFT JOIN rent_bill bill ON bill.id=paid.bill_id ";

    /** 仅对公开房源列出其发行房东的活动，已提交的请求可以在刷新后继续查询。 */
    public List<Offer> offers(long property,BusinessActor actor) {
        var owner=directory.home(property);
        if(owner==null) throw missing();
        long tenant=actor==null?0:actor.userId();
        var rows=db.list("""
                SELECT c.*, (SELECT q.claim_id FROM coupon_claim q WHERE q.campaign_id=c.id AND q.tenant_user_id=?
                    ORDER BY (q.status='SUCCESS') DESC,q.accepted_at DESC LIMIT 1) final_claim,
                    EXISTS(SELECT 1 FROM user_coupon u WHERE u.campaign_id=c.id AND u.tenant_user_id=?) has_ticket
                FROM coupon_campaign c WHERE c.owner_user_id=? AND c.status='OPEN' AND c.claim_end>CURRENT_TIMESTAMP(3)
                ORDER BY c.claim_end,c.id
                """,tenant,tenant,owner.owner());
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
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public PageResult<Ticket> wallet(BusinessActor actor,String state,int page,int size) {
        actor.require("TENANT");PageResult.validate(page,size);
        if(!Set.of("ALL","AVAILABLE","USED","EXPIRED").contains(state)) throw bad("无效的优惠券状态");
        String where=" WHERE u.tenant_user_id=?"+(state.equals("ALL")?"":" AND ("+STATE+")=?");
        var args=new ArrayList<Object>();args.add(actor.userId());if(!state.equals("ALL")) args.add(state);
        long count=db.count("SELECT COUNT(*) FROM user_coupon u"+where,args.toArray());args.add(size);args.add((page-1)*size);
        return new PageResult<>(db.list(TICKETS+where+" ORDER BY u.id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(Ticket::of).toList(),page,size,count);
    }

    public Feed feed(BusinessActor actor,int page,int size,Long focus){
        PageResult.validate(page,size);
        long who=actor==null?0:actor.userId();
        var now=java.time.Instant.now();
        var when=java.sql.Timestamp.from(now);
        String from="""
            FROM coupon_campaign c JOIN trade_party u ON u.id=c.owner_user_id AND u.enabled
            WHERE c.status='OPEN' AND c.claim_end>?
            """;
        String order=" ORDER BY (c.claim_start<=?) DESC,c.claim_end,c.id";
        if(focus!=null){
            var loc=db.one("SELECT pos FROM (SELECT c.id,ROW_NUMBER() OVER("+order+") pos "+from+") f WHERE f.id=?",
                    when,when,focus);
            if(loc!=null)page=Math.toIntExact((loc.number("pos")-1)/size+1);
        }
        var rows=db.list("SELECT c.*,COALESCE(NULLIF(u.display_name,''),u.username) owner_name "+from+order+" LIMIT ? OFFSET ?",
                when,when,size,(page-1)*size);
        var items=new ArrayList<Activity>();
        var mine=new LinkedHashMap<Long,Result>();
        var ids=rows.stream().map(r->r.number("id")).toList();
        if(!ids.isEmpty() && who>0){
            var params=new ArrayList<Object>();
            params.add(who);
            params.addAll(ids);
            for(var r:db.list("""
                SELECT campaign_id,claim_id,status,coupon_id,reason FROM coupon_claim
                WHERE tenant_user_id=? AND campaign_id IN (
                """+String.join(",",Collections.nCopies(ids.size(),"?"))+") ORDER BY accepted_at",params.toArray())){
                mine.put(r.number("campaign_id"),new Result(r.text("claim_id"),r.text("status"),r.nullable("coupon_id"),r.text("reason")));
            }
        }
        var meters=stream.readPage(ids,who);
        for(var row:rows){
            long id=row.number("id");
            var meter=meters.get(id);
            if(meter.claim()!=null)mine.putIfAbsent(id,new Result(meter.claim(),"PROCESSING",null,null));
            items.add(new Activity(id,row.number("owner_user_id"),row.text("owner_name"),row.text("name"),
                row.number("threshold_fen"),row.number("discount_fen"),row.time("claim_start"),
                row.time("claim_end"),row.time("use_until"),meter.state(),meter.stock()));
        }
        return new Feed(items,mine,now,page,size,db.count("SELECT COUNT(*) "+from,when));
    }

    private static final String BILL="""
            SELECT b.id,b.contract_id,b.period_no,b.amount_fen,b.status,c.owner_user_id,c.status contract_status,i.status intent_status,
                (c.deadline>CURRENT_TIMESTAMP(3)) in_time,
                EXISTS(SELECT 1 FROM booking_payment p WHERE p.booking_id=i.booking_id AND p.status='PAID') credit,
                NOT EXISTS(SELECT 1 FROM rent_bill prev WHERE prev.contract_id=c.id AND prev.period_no<b.period_no
                    AND prev.status<>'PAID') ordered
            FROM rent_bill b JOIN lease_contract c ON c.id=b.contract_id JOIN lease_intent i ON i.id=c.intent_id
            """;
    private CouponRules.Bill criteria(long bill,BusinessActor actor) {
        actor.require("TENANT");
        var r=db.one(BILL+" WHERE b.id=? AND c.tenant_user_id=?",bill,actor.userId());
        if(r==null)throw missing();
        return criteria(r);
    }

    private CouponRules.Bill criteria(BusinessStore.Row r){
        boolean first=r.number("period_no")==1;
        boolean payable="PENDING".equals(r.text("status")) && r.number("ordered")==1 &&
                (first?"SIGNED".equals(r.text("contract_status")) && "DRAFT".equals(r.text("intent_status")) && r.number("in_time")==1
                        :Set.of("ACTIVE","ENDED").contains(r.text("contract_status")) && Set.of("ACTIVE","ENDED").contains(r.text("intent_status")));
        long credit=first && r.number("credit")==1?com.enjoyrent.booking.service.DepositService.AMOUNT_FEN:0;
        return new CouponRules.Bill(r.number("owner_user_id"),r.number("amount_fen"),credit,first,payable);
    }

    public record MatchingBill(long contractId,long billId,long amountFen,long actualDiscountFen,long payableFen) {}

    /** 券包反查只读取本人在该房东名下的未付首期，同选券和核销共用权威规则。 */
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public PageResult<MatchingBill> applicable(BusinessActor actor,long id,int page,int size) {
        actor.require("TENANT");
        PageResult.validate(page,size);
        var ticket=db.one("SELECT * FROM user_coupon WHERE id=? AND tenant_user_id=?",id,actor.userId());
        if(ticket==null)throw missing();
        var now=java.time.Instant.now();
        var list=new ArrayList<MatchingBill>();
        for(var row:db.list(BILL+"""
            WHERE c.tenant_user_id=? AND c.owner_user_id=? AND b.status='PENDING' AND b.period_no=1
              AND c.status='SIGNED' ORDER BY b.id DESC
            """,actor.userId(),ticket.number("owner_user_id"))){
            var q=CouponRules.quote(criteria(row),ticket,now);
            if(q.eligible())list.add(new MatchingBill(row.number("contract_id"),row.number("id"),
                    row.number("amount_fen"),q.discountFen(),q.payableFen()));
        }
        int offset=Math.min(list.size(),(page-1)*size);
        return new PageResult<>(list.subList(offset,Math.min(offset+size,list.size())),page,size,list.size());
    }

    private List<Option> choices(CouponRules.Bill criteria,BusinessActor actor,java.time.Instant now){
        return db.list(TICKETS+" WHERE u.tenant_user_id=? ORDER BY u.discount_fen DESC,u.use_until,u.id",actor.userId())
                .stream().map(row->{
                    var q=CouponRules.quote(criteria,row,now);
                    return new Option(Ticket.of(row),q.eligible(),q.code(),q.code().text,q.discountFen(),q.payableFen());
                }).sorted(Comparator.comparing(Option::eligible).reversed()).toList();
    }

    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Options options(long bill,BusinessActor actor,int page,int size){
        PageResult.validate(page,size);
        var criteria=criteria(bill,actor);
        var now=java.time.Instant.now();
        var options=choices(criteria,actor,now);
        int offset=Math.min((page-1)*size,options.size());
        return new Options(bill,criteria.gross(),criteria.credit(),criteria.balance(),now,
            (int)options.stream().filter(Option::eligible).count(),options.subList(offset,Math.min(offset+size,options.size())),
            page,size,options.size());
    }

    public List<Ticket> forBill(long bill,BusinessActor actor){
        return choices(criteria(bill,actor),actor,java.time.Instant.now()).stream()
                .filter(Option::eligible).map(Option::ticket).toList();
    }
}
