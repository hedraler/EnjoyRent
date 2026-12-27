package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.CreatorContentRecord;
import com.enjoyrent.promotion.model.CreatorOverviewRecord;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 创作者工作台聚合查询。所有子查询、分页列表和总数都限定服务端认证的当前用户。 */
@Mapper
public interface CreatorWorkspaceMapper {
    String CONTENT_FILTER = """
            WHERE p.author_user_id=#{userId} AND p.status='PUBLIC'
            <if test="kind == 'normal'">AND p.cooperation_id IS NULL</if>
            <if test="kind == 'promotion'">AND p.cooperation_id IS NOT NULL</if>
            """;

    /** 汇总本人公开内容、未到期合作及待确认报价，收益只累计未冲正的已结算净额。 */
    @Select("""
            <script>SELECT
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC') published_count,
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC' AND cooperation_id IS NULL) normal_count,
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC' AND cooperation_id IS NOT NULL) promotion_count,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='ACTIVE' AND expires_at>CURRENT_TIMESTAMP(3)) active_cooperations,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='ACTIVE' AND expires_at>CURRENT_TIMESTAMP(3) AND expires_at&lt;=CURRENT_TIMESTAMP(3)+INTERVAL 3 DAY) expiring_cooperations,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='PENDING' AND expires_at>CURRENT_TIMESTAMP(3)) pending_offers,
              (SELECT COALESCE(SUM(net_fen),0) FROM creator_reward_summary WHERE creator_user_id=#{userId}) settled_net_fen</script>
            """)
    @Select(databaseId="postgresql",value="""
            <script>SELECT
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC') published_count,
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC' AND cooperation_id IS NULL) normal_count,
              (SELECT COUNT(*) FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC' AND cooperation_id IS NOT NULL) promotion_count,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='ACTIVE' AND expires_at>statement_timestamp()) active_cooperations,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='ACTIVE' AND expires_at>statement_timestamp() AND expires_at&lt;=statement_timestamp()+interval '3 day') expiring_cooperations,
              (SELECT COUNT(*) FROM cooperation WHERE creator_user_id=#{userId} AND status='PENDING' AND expires_at>statement_timestamp()) pending_offers,
              (SELECT COALESCE(SUM(net_fen),0) FROM creator_reward_summary WHERE creator_user_id=#{userId}) settled_net_fen</script>
            """)
    CreatorOverviewRecord stats(@Param("userId") long userId,@Param("projected") boolean projected);

    /** 按已校验类型分页读取本人最近发布的帖子和实时互动数。 */
    @Select("<script>SELECT " + CommunityPostMapper.CREATOR_FIELDS + CommunityPostMapper.PAGE_FROM
            + CONTENT_FILTER + " ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<CreatorContentRecord> posts(
            @Param("userId") long userId,
            @Param("kind") String kind,
            @Param("size") int size,
            @Param("offset") int offset);
}
