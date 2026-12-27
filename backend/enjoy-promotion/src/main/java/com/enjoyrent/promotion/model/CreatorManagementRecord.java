package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 管理页查询的内部结果，不向客户端暴露数据库原始快照。 */
public final class CreatorManagementRecord {
    /** 仅用于归集持久层查询结果，禁止实例化。 */
    private CreatorManagementRecord() {}
    /** 承接内容、合作或奖励按状态分组后的一项计数。 */
    @Getter @Setter
    public static class Count {
        private String status;
        private long count;
    }
    /** 在互动统计之外保留原帖配图数量，供服务区分帖子自带图片和房源配图。 */
    @Getter @Setter
    public static class Content extends CreatorContentRecord {
        private int photoCount;
    }
    /** 组合奖励、原预约房源及冲正记录，保留金额和异议版本供创作者核对。 */
    @Getter @Setter
    public static class Reward {
        private long version;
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
