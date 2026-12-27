package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.PromotionSourceRecord;

import org.apache.ibatis.annotations.*;

/** 推广触达记录的数据访问接口，负责保存有效点击及选择最近六十天内仍有效的最后来源。归因资格由业务服务检查。 */
@Mapper
public interface PromotionSourceMapper {

    /** 只查当前访问者的点击，房源锁内重新读取时不能复用 MyBatis 会话缓存。 */
    @Select("SELECT post_id FROM promotion_touch WHERE tenant_user_id=#{tenantId} AND click_id=#{clickId}")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long recordedPost(@Param("tenantId") long tenantId, @Param("clickId") String clickId);

    /** 保存通过校验的本人访问记录，不接受客户端指定受益人。 */
    @Insert(
            """
            INSERT INTO promotion_touch(tenant_user_id, post_id, cooperation_id, unit_id, click_id)
            VALUES(#{tenantId}, #{postId}, #{cooperationId}, #{unitId}, #{clickId})
            """)
    int insert(
            @Param("tenantId") long tenantId,
            @Param("postId") long postId,
            @Param("cooperationId") long cooperationId,
            @Param("unitId") long unitId,
            @Param("clickId") String clickId);

    /**
     * 在房源锁保护下选择最后有效触达，同时间按触达主键倒序。
     * 创作者可能在触达后取得房东身份。先排除同一产权人名下的合作，再取最近一条有效来源。
     */
    @Select(
            """
            SELECT t.id touch_id, t.post_id, c.id cooperation_id, c.creator_user_id,
                   c.arrival_fen, c.deal_fen, c.rules_version
            FROM promotion_touch t JOIN cooperation c ON c.id=t.cooperation_id AND c.unit_id=t.unit_id
            JOIN community_post p ON p.id=t.post_id AND p.cooperation_id=c.id AND p.author_user_id=c.creator_user_id
            JOIN author_card a ON a.id=c.creator_user_id
            JOIN unit_card u ON u.id=c.unit_id
            JOIN listing_card h ON h.id=u.property_id AND h.owner_user_id=c.owner_user_id
            WHERE t.tenant_user_id=#{tenantId} AND t.unit_id=#{unitId}
              AND t.created_at>=CURRENT_TIMESTAMP(3)-INTERVAL 60 DAY
              AND c.status='ACTIVE' AND c.expires_at>CURRENT_TIMESTAMP(3)
              AND p.status='PUBLIC' AND a.enabled=TRUE AND c.creator_user_id<>#{tenantId}
              AND c.creator_user_id<>h.owner_user_id
              AND NOT EXISTS (
                    SELECT 1 FROM owner_badge o
                    WHERE o.user_id=c.creator_user_id AND o.verified_owner_id=h.verified_owner_id
              )
            ORDER BY t.created_at DESC, t.id DESC LIMIT 1
            """)
    @Select(databaseId="postgresql",value=
            """
            SELECT t.id touch_id, t.post_id, c.id cooperation_id, c.creator_user_id,
                   c.arrival_fen, c.deal_fen, c.rules_version
            FROM promotion_touch t JOIN cooperation c ON c.id=t.cooperation_id AND c.unit_id=t.unit_id
            JOIN community_post p ON p.id=t.post_id AND p.cooperation_id=c.id AND p.author_user_id=c.creator_user_id
            JOIN author_card a ON a.id=c.creator_user_id
            JOIN unit_card u ON u.id=c.unit_id
            JOIN listing_card h ON h.id=u.property_id AND h.owner_user_id=c.owner_user_id
            WHERE t.tenant_user_id=#{tenantId} AND t.unit_id=#{unitId}
              AND t.created_at>=statement_timestamp()-interval '60 day'
              AND c.status='ACTIVE' AND c.expires_at>statement_timestamp()
              AND p.status='PUBLIC' AND a.enabled=TRUE AND c.creator_user_id<>#{tenantId}
              AND c.creator_user_id<>h.owner_user_id
              AND NOT EXISTS (
                    SELECT 1 FROM owner_badge o
                    WHERE o.user_id=c.creator_user_id AND o.verified_owner_id=h.verified_owner_id
              )
            ORDER BY t.created_at DESC, t.id DESC LIMIT 1
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    PromotionSourceRecord latest(@Param("unitId") long unitId, @Param("tenantId") long tenantId);
}
