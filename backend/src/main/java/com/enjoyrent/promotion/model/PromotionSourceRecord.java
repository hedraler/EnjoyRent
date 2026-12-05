package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 有效推广触达的联合查询结果，承载触达标识、关联帖子和合作报价。业务服务将其转换为预约使用的固定来源快照。 */
@Getter
@Setter
public class PromotionSourceRecord {
    private Long touchId;
    private Long postId;
    private Long cooperationId;
    private Long creatorUserId;
    private Long arrivalFen;
    private Long dealFen;
    private String rulesVersion;
}
