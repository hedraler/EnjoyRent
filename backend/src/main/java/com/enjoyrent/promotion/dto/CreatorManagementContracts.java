package com.enjoyrent.promotion.dto;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.model.UnitUnavailableReason;
import java.time.Instant;
import java.util.Map;

/** 创作者四个管理页的只读投影；金额以分计，不返回房源私有地址或租客资料。 */
public final class CreatorManagementContracts {
    private CreatorManagementContracts() {}

    public record PropertySummary(Long propertyId, long unitId, String title, String unitName,
            String district, String rentalMode, Double area, Long monthlyRentFen,
            Long photoFileId, String ownerName, boolean available, UnitUnavailableReason unavailableReason) {}

    public record ManagedContent(Post post, long likeCount, long favoriteCount, long commentCount,
            String imageSource, PropertySummary property, String authorizationStatus) {}

    public record ContentPage(Map<String, Long> counts, PageResult<ManagedContent> posts) {}

    public record ManagedCooperation(Cooperation cooperation, PropertySummary property, boolean publishable) {}

    public record CooperationPage(Map<String, Long> counts, long expiringCount,
            PageResult<ManagedCooperation> cooperations) {}

    public record RewardSummary(long settledNetFen, long waitingNetFen, long disputedNetFen) {}

    public record ManagedReward(long id, long bookingId, Long intentId, String kind,
            long grossFen, long feeFen, long netFen, String status, Instant eligibleAt,
            Instant settledAt, Instant reversedAt, String reason, String reversalReason,
            String propertyTitle, long propertyId, long unitId) {}

    public record RewardPage(RewardSummary summary, Map<String, Long> counts, PageResult<ManagedReward> rewards) {}
}
