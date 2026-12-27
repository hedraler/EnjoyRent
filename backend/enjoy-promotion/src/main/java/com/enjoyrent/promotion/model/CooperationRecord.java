package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 推广合作的持久化记录，保存双方身份、独立奖励报价、授权期限及并发版本。接口展示金额由业务服务根据该记录计算。 */
@Getter
@Setter
public class CooperationRecord {
    private Long id;
    private Long unitId;
    private Long ownerUserId;
    private Long creatorUserId;
    private Long arrivalFen;
    private Long dealFen;
    private Long version;
    private String rulesVersion;
    private String status;
    private String reason;
    private String requestId;
    private Instant expiresAt;
    private Instant acceptedAt;
}
