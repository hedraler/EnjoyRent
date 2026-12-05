package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 管理页查询的内部结果，不向客户端暴露数据库原始快照。 */
public final class CreatorManagementRecord {
    private CreatorManagementRecord() {}
    @Getter @Setter
    public static class Count {
        private String status;
        private long count;
    }
    @Getter @Setter
    public static class Content extends CreatorContentRecord {
        private int photoCount;
    }
    @Getter @Setter
    public static class Reward {
        private long id;
        private long bookingId;
        private Long intentId;
        private String kind;
        private long grossFen;
        private long feeFen;
        private long netFen;
        private String status;
        private Instant eligibleAt;
        private Instant settledAt;
        private Instant reversedAt;
        private String reason;
        private String reversalReason;
        private String propertyTitle;
        private long propertyId;
        private long unitId;
    }
}
