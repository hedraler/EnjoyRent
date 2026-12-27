package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** 评论持久化及公开展示查询结果，承载作者、回复关系、软删除状态和访问者点赞信息。删除目标的公开信息由查询层过滤。 */
@Getter
@Setter
public class PostCommentRecord {
    private Long id;
    private Long postId;
    private Long authorUserId;
    private Long replyToCommentId;
    private Long likeCount;
    private String body;
    private String requestId;
    private String username;
    private String displayName;
    private String bio;
    private Long avatarFileId;
    private String replyToUsername;
    private Boolean deleted;
    private Boolean liked;
    private Instant createdAt;
}
