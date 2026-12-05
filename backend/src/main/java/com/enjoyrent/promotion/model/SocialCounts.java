package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 帖子的公开互动统计查询结果，包含点赞、收藏、评论计数及当前访问者的关系状态。 */
@Getter
@Setter
public class SocialCounts {
    private Long likeCount;
    private Long favoriteCount;
    private Long commentCount;
    private Boolean liked;
    private Boolean favorited;
}
