package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.CreatorContentRecord;
import com.enjoyrent.promotion.model.CreatorOverviewRecord;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 创作者工作台聚合查询。所有子查询、分页列表和总数都限定服务端认证的当前用户。 */
@Mapper
public interface CreatorWorkspaceMapper {
    String CONTENT_FILTER = """
            FROM community_post p WHERE p.author_user_id=#{userId} AND p.status='PUBLIC'
            <if test="kind == 'normal'">AND p.cooperation_id IS NULL</if>
            <if test="kind == 'promotion'">AND p.cooperation_id IS NOT NULL</if>
            """;

    /** 汇总本人公开内容、未到期合作及待确认报价，收益只累计未冲正的已结算净额。 */
    @Select("""
            <script>SELECT
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC') published_count,
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC' AND cooperation_id IS NULL) normal_count,
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC' AND cooperation_id IS NOT NULL) promotion_count,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='ACTIVE' AND expires_at>UTC_TIMESTAMP(3)) active_cooperations,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='ACTIVE' AND expires_at>UTC_TIMESTAMP(3) AND expires_at&lt;=UTC_TIMESTAMP(3)+INTERVAL 3 DAY) expiring_cooperations,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='PENDING' AND expires_at>UTC_TIMESTAMP(3)) pending_offers,
              <choose><when test="projected">(SELECT COALESCE(SUM(net_fen),0) FROM creator_reward_summary WHERE creator_user_id=#{userId})</when>
              <otherwise>(SELECT COALESCE(SUM(r.net_fen),0) FROM reward_claim r WHERE r.creator_user_id=#{userId} AND r.status='SETTLED' AND NOT EXISTS(SELECT 1 FROM reward_reversal v WHERE v.reward_id=r.id))</otherwise></choose> settled_net_fen</script>
            """)
    CreatorOverviewRecord stats(@Param("userId") long userId,@Param("projected") boolean projected);

    /** 按已校验类型分页读取本人最近发布的帖子和实时互动数。 */
    @Select("<script>SELECT p.id,"
            + "(SELECT COUNT(*) FROM community_post_like l WHERE l.post_id=p.id) like_count,"
            + "(SELECT COUNT(*) FROM post_favorite f WHERE f.post_id=p.id) favorite_count,"
            + "(SELECT COUNT(*) FROM community_post_comment c WHERE c.post_id=p.id AND c.deleted=FALSE) comment_count "
            + CONTENT_FILTER + " ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<CreatorContentRecord> posts(
            @Param("userId") long userId,
            @Param("kind") String kind,
            @Param("size") int size,
            @Param("offset") int offset);

    /** 与类型列表共用完全相同的身份和公开条件进行计数。 */
    @Select("<script>SELECT COUNT(*) " + CONTENT_FILTER + "</script>")
    long count(@Param("userId") long userId, @Param("kind") String kind);
}
