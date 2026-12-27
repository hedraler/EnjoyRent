package com.enjoyrent.coupon;

import com.enjoyrent.common.business.BusinessStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import static com.enjoyrent.coupon.Coupons.*;

/** 消费受理任务并在一笔本地事务中扣库存、发券和登记结果。事务完成后由调用方确认 Stream。 */
@Service
@RequiredArgsConstructor
public class CouponIssuer {
    private final BusinessStore db;

    /** 按活动行串行核对库存与受理时间。重复投递读取原结果，暂时错误直接回滚。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Outcome issue(Task t,boolean eligible) {
        var c=db.one("SELECT * FROM coupon_campaign WHERE id=? FOR UPDATE",t.campaignId());
        if(db.one("SELECT operation FROM coupon_control WHERE campaign_id=? AND operation='REPAIR' AND expires_at>CURRENT_TIMESTAMP(3)",
                t.campaignId())!=null)throw new IllegalStateException("库存正在核对");
        String id=t.claimId().toString();
        if(c==null) throw new IllegalStateException("受理任务缺少持久活动");
        var previous=db.one("SELECT * FROM coupon_claim WHERE claim_id=?",id);
        if(previous!=null) {
            if(previous.number("campaign_id")!=t.campaignId() || previous.number("tenant_user_id")!=t.tenantId()
                    || previous.number("campaign_version")!=t.version() || previous.time("accepted_at").toEpochMilli()!=t.acceptedAt()
                    || "PROCESSING".equals(previous.text("status"))) throw new IllegalStateException("领取记录待核对");
            return new Outcome(previous.text("status"),previous.number("return_stock")==1,previous.nullable("coupon_id"));
        }
        var accepted=Instant.ofEpochMilli(t.acceptedAt());
        var stop=c.time("stopped_at");
        String failure=null;
        if(c.number("version")!=t.version()) throw new IllegalStateException("受理版本与冻结的活动版本不一致，待核对");
        if(!java.util.Set.of("OPEN","STOPPED").contains(c.text("status"))
                || accepted.isBefore(c.time("claim_start")) || !accepted.isBefore(c.time("claim_end"))
                || (stop!=null && accepted.isAfter(stop))) failure="受理时活动未开放";
        else if(!eligible)
            failure="租客资格已失效";
        else if(db.one("SELECT id FROM user_coupon WHERE campaign_id=? AND tenant_user_id=?",t.campaignId(),t.tenantId())!=null)
            failure="该租客已经领取过本活动优惠券";
        boolean refund=true;
        if(failure==null && db.update("UPDATE coupon_campaign SET remaining=remaining-1 WHERE id=? AND remaining>0",t.campaignId())!=1) {
            failure="活动库存已发完";refund=false;
        }
        db.update("INSERT INTO coupon_claim(claim_id,campaign_id,tenant_user_id,campaign_version,accepted_at,status,reason,return_stock) VALUES(?,?,?,?,?,?,?,?)",
                id,t.campaignId(),t.tenantId(),t.version(),Timestamp.from(accepted),failure==null?"PROCESSING":"FAILED",failure,failure!=null&&refund);
        if(failure!=null) return new Outcome("FAILED",refund,null);
        long ticket=db.insert("""
                INSERT INTO user_coupon(claim_id,campaign_id,tenant_user_id,owner_user_id,name,threshold_fen,discount_fen,use_until)
                VALUES(?,?,?,?,?,?,?,?)
                """,id,t.campaignId(),t.tenantId(),c.number("owner_user_id"),c.text("name"),c.number("threshold_fen"),
                c.number("discount_fen"),Timestamp.from(c.time("use_until")));
        db.update("UPDATE coupon_claim SET status='SUCCESS',coupon_id=? WHERE claim_id=?",ticket,id);
        return new Outcome("SUCCESS",false,ticket);
    }
}
