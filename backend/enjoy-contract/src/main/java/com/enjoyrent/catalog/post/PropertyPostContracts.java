package com.enjoyrent.catalog.post;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.UUID;

/** 首页房源帖子互动的数据契约，只公开展示资料、计数及评论，不暴露实名材料与联系方式。 */
public final class PropertyPostContracts {
    /** 阻止实例化契约容器。 */
    private PropertyPostContracts() { }

    /** 用户自行设置的公开昵称与简介，未设置时使用账号的展示名称。 */
    public record Author(long userId, String displayName, String bio, String username) {
        /** 兼容已有昵称展示调用，未提供账号名时使用展示名。 */
        public Author(long userId,String displayName,String bio){this(userId,displayName,bio,displayName);}
    }

    /** 房源帖子的房东信息、公开互动计数和当前访问者的点赞收藏状态。 */
    public record Social(Author owner, long likeCount, long favoriteCount, long commentCount,
                         boolean liked, boolean favorited) { }

    /** 公开文字评论，作者身份从认证上下文取得，不能由客户端冒用。 */
    public record Comment(long id, Author author, String body, Instant createdAt, Long replyToCommentId,
                          String replyToUsername,long likeCount,boolean liked) {
        /** 兼容既有回复视图，尚无点赞状态时按零计数展示。 */
        public Comment(long id,Author author,String body,Instant createdAt,Long replyToCommentId){this(id,author,body,createdAt,replyToCommentId,null,0,false);}
        /** 普通评论不指定回复目标，兼容已有公开评论调用。 */
        public Comment(long id, Author author, String body, Instant createdAt) {
            this(id, author, body, createdAt, null);
        }
    }

    /** 评论输入；同一房源和账号下，UUID重试返回首次保存的结果。 */
    public record WriteComment(@NotBlank @Size(max=1000) String body, @NotNull UUID requestId,
                               @Positive Long replyToCommentId) {
        /** 创建不带回复目标的普通评论输入。 */
        public WriteComment(String body, UUID requestId) { this(body, requestId, null); }
    }
}
