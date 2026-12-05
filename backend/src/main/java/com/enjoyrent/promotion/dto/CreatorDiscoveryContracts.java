package com.enjoyrent.promotion.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 创作者寻找合作的公开房源投影；不包含门牌、产权凭证、联系方式或他人的合作报价。 */
public final class CreatorDiscoveryContracts {
    private CreatorDiscoveryContracts() {}

    public record Unit(long unitId, String name, BigDecimal area, long monthlyRentFen,
                       boolean previouslyCooperated) {}
    public record Property(long propertyId, String title, String city, String district, String community,
                           String rentalMode, List<Long> photoFileIds, String ownerName,
                           Instant updatedAt, List<Unit> units) {}
    public record Region(String city, String district) {}
}
