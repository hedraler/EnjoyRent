package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 创作者本人当页帖子及实时互动统计。作者和可见状态由各列表在分页前限定。 */
@Getter
@Setter
public class CreatorContentRecord extends PostPageRecord {
    private long likeCount;
    private long favoriteCount;
    private long commentCount;
}
