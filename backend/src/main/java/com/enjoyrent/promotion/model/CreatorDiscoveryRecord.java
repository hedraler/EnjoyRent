package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.Instant;

/** 批量组装房源与出租对象，原始照片字段只在服务内部解析。 */
public final class CreatorDiscoveryRecord {
    private CreatorDiscoveryRecord() {}
    @Getter @Setter
    public static class Property {
        private long propertyId;
        private String title;
        private String city;
        private String district;
        private String community;
        private String rentalMode;
        private String photoIdsJson;
        private String ownerName;
        private Instant updatedAt;
    }
    @Getter @Setter
    public static class Unit {
        private long propertyId;
        private long unitId;
        private String name;
        private BigDecimal area;
        private long monthlyRentFen;
        private boolean previouslyCooperated;
    }
}
