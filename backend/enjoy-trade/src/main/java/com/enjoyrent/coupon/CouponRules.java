package com.enjoyrent.coupon;

import com.enjoyrent.common.business.BusinessStore.Row;
import java.time.Instant;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 查询与付款共用的优先级和金额计算。原额判门槛，剩余为抵扣上限。 */
public final class CouponRules {
    private CouponRules(){}
    public record Bill(long owner,long gross,long credit,boolean first,boolean payable) {
        public Bill {
            if(gross<=0 || credit<0 || credit>gross)throw conflict("账单金额与预约款不符");
        }
        public long balance(){return gross-credit;}
    }
    public enum Reason {
        ELIGIBLE("可以使用"), USED("已核销"), EXPIRED("已过使用期限"),
        NOT_FIRST("仅适用于首期租金"), BILL_CLOSED("账单目前不可支付"),
        OWNER_MISMATCH("发行房东与合同收款人不同"), BELOW_THRESHOLD("原账单金额未满门槛"),
        FULL_CREDIT("预约款已抵清本期租金");
        public final String text;
        Reason(String text){this.text=text;}
    }
    public record Quote(Reason code,long discountFen,long payableFen){
        public boolean eligible(){return code==Reason.ELIGIBLE;}
        public long require(){
            if(code==Reason.FULL_CREDIT)return 0;
            if(!eligible())throw conflict(code.text+"，请重新选择优惠券");
            return discountFen;
        }
    }
    public static Quote quote(Bill bill,Row coupon,Instant now){
        if(coupon==null)throw conflict("找不到本人持有的优惠券，请重新核对");
        Reason reason;
        if(coupon.time("used_at")!=null)reason=Reason.USED;
        else if(!coupon.time("use_until").isAfter(now))reason=Reason.EXPIRED;
        else if(!bill.first())reason=Reason.NOT_FIRST;
        else if(!bill.payable())reason=Reason.BILL_CLOSED;
        else if(bill.owner()!=coupon.number("owner_user_id"))reason=Reason.OWNER_MISMATCH;
        else if(bill.gross()<coupon.number("threshold_fen"))reason=Reason.BELOW_THRESHOLD;
        else if(bill.balance()==0)reason=Reason.FULL_CREDIT;
        else reason=Reason.ELIGIBLE;
        long discount=reason==Reason.ELIGIBLE?Math.min(bill.balance(),coupon.number("discount_fen")):0;
        return new Quote(reason,discount,bill.balance()-discount);
    }
}
