package com.enjoyrent.promotion.dto;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.model.UnitUnavailableReason;
import java.time.Instant;
import java.util.Map;

/** 创作者四个管理页的只读投影；金额以分计，不返回房源私有地址或租客资料。 */
public final class CreatorManagementContracts {
    /** 仅用于归集创作者管理页的响应类型，禁止实例化。 */
    private CreatorManagementContracts() {
    }

    /** 描述推广关联的出租单元及其可用性。单元不可公开展示时仅保留定位信息和不可用原因。 */
    public record PropertySummary(Long propertyId, long unitId, String title, String unitName,
            String district, String rentalMode, Double area, Long monthlyRentFen,
            Long photoFileId, String ownerName, boolean available, UnitUnavailableReason unavailableReason) {}

    /** 汇集本人帖子、互动计数和图片来源，推广帖另附房源摘要与授权状态。 */
    public record ManagedContent(Post post, long likeCount, long favoriteCount, long commentCount,
            String imageSource, PropertySummary property, String authorizationStatus) {}

    /** 返回本人内容列表及同一筛选范围内各可见状态的数量。 */
    public record ContentPage(Map<String, Long> counts, PageResult<ManagedContent> posts) {}

    /** 提供本人合作详情、出租单元摘要及当前能否发布推广帖的判断结果。 */
    public record ManagedCooperation(Cooperation cooperation, PropertySummary property, boolean publishable) {}

    /** 标明原出租对象、本人当前报价和曾获授权的历史。下架后的既有合作可以不返回房源编号。 */
    public record UnitEntry(Long propertyId, long unitId, ManagedCooperation current, boolean previouslyCooperated) {}

    /** 返回合作分页、状态计数及未来三天内到期的有效合作数量。 */
    public record CooperationPage(Map<String, Long> counts, long expiringCount,
            PageResult<ManagedCooperation> cooperations) {}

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
