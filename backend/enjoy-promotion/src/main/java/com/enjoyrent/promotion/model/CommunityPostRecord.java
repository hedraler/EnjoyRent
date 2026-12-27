package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 社区帖子的持久化及作者查询结果，承载正文、图片引用、合作关联和公开状态。仅供数据访问与业务组装使用。 */
@Getter
@Setter
public class CommunityPostRecord {
    private Long id;
    private Long authorUserId;
    private Long cooperationId;
    private Long version;
    private String title;
    private String body;
    private String photoIdsJson;
    private String status;
    private String authorUsername;
    private Instant createdAt;
}
