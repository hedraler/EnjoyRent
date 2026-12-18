package com.enjoyrent.promotion.model;

import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import tools.jackson.databind.JsonNode;

/** 当前页所关联的合作及其房源现状，仅用于只读展示，不参与加锁后的写入校验。 */
@Getter
@Setter
public class PromotionCardRecord extends RentalUnitContext {
    private long cooperationId;
    private long creatorUserId;
    private String cooperationStatus;
    private Instant expiresAt;
    private String ownerUsername;
    private boolean rented;
    private boolean relatedOwner;
    private boolean creatorEnabled;

    /** 保存一次解析得到的当前快照和展示规则判定结果，让同一授权的多篇帖子共享房源信息。 */
    public record Card(
            PromotionCardRecord unit,
            JsonNode snapshot,
            UnitUnavailableReason reason,
            String authorizationStatus,
            boolean publishable) {
    }
}
