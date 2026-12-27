package com.enjoyrent.coupon;

import java.time.Instant;
import java.util.UUID;
import jakarta.validation.constraints.*;
import com.enjoyrent.common.business.BusinessStore.Row;

/** 优惠券接口数据和发券任务。金额为分，所有截止时间为排他端点。 */
public final class Coupons {
    /** 数据类型容器无需实例化。 */
    private Coupons() {}
    /** 房东填写的优惠规则、数量和时间，版本用于防止覆盖另一份草稿。 */
    public record Draft(@NotBlank @Size(max=80) String name, @NotNull @PositiveOrZero Long thresholdFen,
            @NotNull @Positive Long discountFen, @NotNull @Positive Integer total, @NotNull Instant claimStart,
            @NotNull Instant claimEnd, @NotNull Instant useUntil, Long version) {}
    /** 房东本人可见的活动规则和持久库存统计。 */
    public record Campaign(long id,long ownerId,String name,long thresholdFen,long discountFen,int total,
            int remaining,long claimed,long used,long expired,String status,long version,Instant claimStart,
            Instant claimEnd,Instant useUntil,Instant stoppedAt,String stage,Long accepting,Long processing) {
        Campaign withMeter(CouponStream.Meter meter){
            String phase=switch(status){
                case "DRAFT","PREPARING","STOPPED" -> status;
                default -> meter.state();
            };
            Long stock="DRAFT".equals(status)?Long.valueOf(total):meter.stock();
            return new Campaign(id,ownerId,name,thresholdFen,discountFen,total,remaining,claimed,used,expired,status,
                version,claimStart,claimEnd,useUntil,stoppedAt,phase,stock,
                stock==null?null:Math.max(0L,remaining-stock));
        }
        /** 从活动和券的聚合查询组装管理列表。 */
        static Campaign of(Row r) {return new Campaign(r.number("id"),r.number("owner_user_id"),r.text("name"),
                r.number("threshold_fen"),r.number("discount_fen"),(int)r.number("total"),(int)r.number("remaining"),
                r.number("total")-r.number("remaining"),r.number("used"),r.number("expired"),r.text("status"),
                r.number("version"),r.time("claim_start"),r.time("claim_end"),r.time("use_until"),r.time("stopped_at"),r.text("status"),null,null);}
    }
    /** 房源详情的领券入口，仅返回当前登录租客自己的领取编号。 */
    public record Offer(long id,String name,long thresholdFen,long discountFen,Instant claimStart,Instant claimEnd,
            Instant useUntil,String state,String claimId) {}
    /** 租客持有的券及发行方、规则快照和使用状态。 */
    public record Ticket(long id,long campaignId,long ownerId,String ownerName,String name,long thresholdFen,
            long discountFen,Instant useUntil,String status,Long billId,Long contractId,Instant usedAt) {
        /** 将持久快照与查询时的状态组合为券包条目。 */
        static Ticket of(Row r) {return new Ticket(r.number("id"),r.number("campaign_id"),r.number("owner_user_id"),
                r.text("owner_name"),r.text("name"),r.number("threshold_fen"),r.number("discount_fen"),
                r.time("use_until"),r.text("coupon_status"),r.nullable("bill_id"),r.nullable("contract_id"),r.time("used_at"));}
    }
    /** 受理或最终领取结果。成功时可直接使用返回的券号。 */
    public record Option(Ticket ticket,boolean eligible,CouponRules.Reason reasonCode,String reason,
                         long actualDiscountFen,long payableFen){}
    public record Options(long billId,long amountFen,long creditFen,long payableFen,Instant serverTime,
                          int eligibleCount,java.util.List<Option> items,int page,int size,long total){}
    public record Activity(long id,long ownerId,String ownerName,String name,long thresholdFen,long discountFen,
                           Instant claimStart,Instant claimEnd,Instant useUntil,String state,Long remaining){}
    public record Feed(java.util.List<Activity> items,java.util.Map<Long,Result> claims,
                       Instant serverTime,int page,int size,long total){}
    public record Result(String claimId,String status,Long couponId,String reason) {}
    /** Redis 原子受理的任务，附带消息编号和服务端受理毫秒。 */
    public record Task(String entry,UUID claimId,long campaignId,long tenantId,long version,long acceptedAt) {}
    /** 已提交的处理结论，决定确认消息或执行幂等返还。 */
    public record Outcome(String status,boolean returnStock,Long couponId) {}
}
