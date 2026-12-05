package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 创作者本人最近公开帖子的标识和互动聚合，不包含其他账号私有资料。 */
@Getter
@Setter
public class CreatorContentRecord {
    private long id;
    private long likeCount;
    private long favoriteCount;
    private long commentCount;
}
