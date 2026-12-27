package com.enjoyrent.support.social;

import com.enjoyrent.catalog.post.PropertyPostContracts.Author;
import java.time.Instant;

/** 互动通知与当前关注关系的数据契约。通知保留历史事件，关注状态始终来自当前关系表，不暴露账号私有资料。 */
public final class SocialContracts {
    /** 禁止实例化契约容器。 */
    private SocialContracts() { }

    /** 当前访问者是否关注对方、对方是否仍关注访问者；两个方向独立查询。 */
    public record FollowState(boolean following, boolean followsMe) { }

    /** 本人的互动通知，房源下架或评论删除时保留记录并返回明确的不可用状态。 */
    public record Activity(long id, String kind, Author actor, Instant createdAt, Instant readAt,
                           Long propertyId, String propertyTitle, Long photoFileId, boolean propertyAvailable,
                           Long commentId, String body, boolean commentDeleted, boolean reply,
                           FollowState relationship) { }
}
