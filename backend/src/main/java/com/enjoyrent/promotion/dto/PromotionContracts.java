package com.enjoyrent.promotion.dto;

import com.fasterxml.jackson.annotation.JsonAlias;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 推广合作和社区接口的数据契约，承载请求、公开内容、报价展示及预约来源快照。身份、费率和状态由后端确定。 */
public final class PromotionContracts {

    /** 禁止实例化数据契约容器。 */
    private PromotionContracts() {
    }

    /** 一次合作报价，金额单位为分，到场和成交分别报价。 */
    public record Offer(
            @Positive long unitId,
            @Min(0) @Max(100000000) long arrivalFen,
            @Min(0) @Max(100000000) long dealFen,
            @NotNull Instant expiresAt,
            @NotNull UUID requestId) {}

    /** 合作决定，版本用于防止旧页面覆盖，原因用于审计。 */
    public record Decision(
            @Min(0) long version, @NotNull Boolean approve, @NotBlank @Size(max = 500) String reason) {}

    /** 帖子内容输入，图片可为空；创作者发布入口必须关联一个已经生效的本人推广合作。 */
    public record PostInput(
            @NotBlank @Size(max = 100) String title,
            @NotBlank @Size(max = 5000) String body,
            @NotNull @Size(max = 9) List<@NotNull @Positive Long> photoFileIds,
            @Positive Long cooperationId,
            @Size(max = 50) String province,
            @Size(max = 50) String city,
            @Size(max = 50) String district) {

        /** 兼容现有合作调用；普通帖子仍需通过发布校验补齐地区。 */
        public PostInput(String title, String body, List<Long> photos, Long cooperationId) {
            this(title, body, photos, cooperationId, "", "", "");
        }
    }

    /** 撤销或隐藏决定，携带并发版本和处理原因。 */
    public record Hide(@Min(0) long version, @NotBlank @Size(max = 500) String reason) {}

    /** 合作只读视图，分别展示到场及成交奖励的总额、服务费与实得。 */
    public record Cooperation(
            long id,
            long unitId,
            long ownerUserId,
            long creatorUserId,
            long arrivalFen,
            long arrivalFeeFen,
            long arrivalNetFen,
            long dealFen,
            long dealFeeFen,
            long dealNetFen,
            int feePerMille,
            String rulesVersion,
            Instant expiresAt,
            String status,
            long version,
            String reason) {}

    /**
     * 公开帖子视图，photoFileIds 为最终展示图片（帖子原图优先、公开房源图片兜底、均无则为空）。
     * 包含最小作者信息及动态卡片能力；合作失效保留内容历史，但卡片不能产生新来源。
     */
    public record Post(
            long id,
            long authorUserId,
            String title,
            String body,
            List<Long> photoFileIds,
            Long cooperationId,
            Long unitId,
            Long propertyId,
            boolean cardActive,
            String status,
            long version,
            Instant createdAt,
            String province,
            String city,
            String district,
            String rentalMode,
            String community,
            String unitName,
            BigDecimal unitArea,
            Long monthlyRentFen,
            boolean postViewed,
            boolean propertyViewed,
            String authorUsername) {

        /** 组合访问者独立的帖子及房源阅读状态，不改写公开内容。 */
        public Post withViews(boolean postViewed, boolean propertyViewed) {
            return new Post(
                    id,
                    authorUserId,
                    title,
                    body,
                    photoFileIds,
                    cooperationId,
                    unitId,
                    propertyId,
                    cardActive,
                    status,
                    version,
                    createdAt,
                    province,
                    city,
                    district,
                    rentalMode,
                    community,
                    unitName,
                    unitArea,
                    monthlyRentFen,
                    postViewed,
                    propertyViewed,
                    authorUsername);
        }
    }

    /** 出租单元详情页的公开帖子摘要。 */
    public record UnitPostSummary(long id, String title, String excerpt, String authorUsername,
                                  Instant createdAt, Long coverFileId) {}

    /** 预约使用的固定推广来源快照，保留历史字段别名兼容已经保存的JSON。 */
    public record Source(
            long touchId,
            long postId,
            long cooperationId,
            @JsonAlias("promoterUserId") long creatorUserId,
            long arrivalFen,
            long dealFen,
            int feePerMille,
            String rulesVersion) {}
}
