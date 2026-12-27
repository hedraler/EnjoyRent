package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 出租对象当前房源版本的查询结果，汇集房源归属、稳定产权人及版本快照。业务服务据此执行可用性检查和固定顺序的并发控制。 */
@Getter
@Setter
public class RentalUnitContext {
    private Long id;
    private Long unitId;
    private Long ownerUserId;
    private Long verifiedOwnerId;
    private Long version;
    private Integer revisionNumber;
    private Boolean published;
    private String rentalMode;
    private String addressKey;
    private String status;
    private String snapshotJson;
    private Instant createdAt;
    private Instant updatedAt;
}
