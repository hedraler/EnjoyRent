package com.enjoyrent.booking.creator;

import com.enjoyrent.common.api.PageResult;
import java.time.Instant;
import java.util.Map;

public final class CreatorRewards {
    private CreatorRewards(){}
    /** 按已结算、异议期和争议冻结分别汇总净收益，已冲正奖励不计入已结算净额。 */
    public record RewardSummary(long settledNetFen, long waitingNetFen, long disputedNetFen) {}

    /** 创作者本人的收益明细，版本用于异议重提时核对当前轮次。 */
    public record ManagedReward(long id, long bookingId, Long intentId, String kind,
            long grossFen, long feeFen, long netFen, String status, Instant eligibleAt,
            Instant settledAt, Instant reversedAt, String reason, String reversalReason,
            String propertyTitle, long propertyId, long unitId, long version) {}

    /** 在同一响应中提供本人全部收益汇总、当前筛选范围的状态计数及当页奖励明细。 */
    public record RewardPage(RewardSummary summary, Map<String, Long> counts, PageResult<ManagedReward> rewards) {}
}
