package com.enjoyrent.promotion.dto;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;

/** 创作者工作台的只读概览契约，所有计数和金额均从当前账号的持久化记录计算。 */
public final class CreatorWorkspaceContracts {
    /** 禁止实例化契约容器。 */
    private CreatorWorkspaceContracts() {
    }

    /** 已发布内容、未到期授权、待确认报价和扣除冲正后的已结算净收益，金额单位为分。 */
    public record Stats(
            long publishedCount,
            long normalCount,
            long promotionCount,
            long activeCooperations,
            long expiringCooperations,
            long pendingOffers,
            long settledNetFen) {}

    /** 最近公开帖子及当前点赞、收藏和未删除评论数量。 */
    public record Content(Post post, long likeCount, long favoriteCount, long commentCount) {}

    /** 当前账号概览与指定内容类型的分页，不接受客户端指定其他创作者身份。 */
    public record Overview(Stats stats, PageResult<Content> posts) {}
}
