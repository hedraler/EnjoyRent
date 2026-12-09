package com.enjoyrent.promotion.dto;

import jakarta.validation.constraints.*;

import java.time.Instant;
import java.util.UUID;

/** 社区评论及公开作者信息的数据契约，传递纯文本、公开计数和访问者关系。所有类型均排除联系方式、角色及私有认证资料。 */
public final class PostCommentContracts {

    /** 禁止实例化评论数据契约容器。 */
    private PostCommentContracts() {
    }

    /** 评论及公开主页使用的最小作者资料。 */
    public record Author(long userId, String username, String displayName, String bio, Long avatarFileId) {
        public Author(long userId,String username,String displayName,String bio) {
            this(userId,username,displayName,bio,null);
        }
    }

    /** 帖子互动统计及当前访问者关系，计数由服务器确定。 */
    public record Social(
            long likeCount,
            long favoriteCount,
            long commentCount,
            boolean liked,
            boolean favorited) {}

    /** 公开评论与回复视图，包含本人点赞状态，不显示已删除回复目标的用户名。 */
    public record Comment(
            long id,
            Author author,
            String body,
            Instant createdAt,
            Long replyToCommentId,
            String replyToUsername,
            long likeCount,
            boolean liked) {}

    /** 评论及回复输入，UUID用于同一账号同一帖子内的重试去重。 */
    public record WriteComment(
            @NotBlank @Size(max = 1000) String body,
            @NotNull UUID requestId,
            @Positive Long replyToCommentId) {}
}
