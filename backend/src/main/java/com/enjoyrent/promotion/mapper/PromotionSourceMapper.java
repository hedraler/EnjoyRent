package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.PromotionSourceRecord;

import org.apache.ibatis.annotations.*;

/** 推广触达记录的数据访问接口，负责保存有效点击及选择最近六十天内仍有效的最后来源。归因资格由业务服务检查。 */
@Mapper
public interface PromotionSourceMapper {

    /** 保存通过校验的本人访问记录，不接受客户端指定受益人。 */
    @Insert(
            """
            INSERT INTO promotion_touch(tenant_user_id, post_id, cooperation_id, unit_id)
            VALUES(#{tenantId}, #{postId}, #{cooperationId}, #{unitId})
            """)
    int insert(
            @Param("tenantId") long tenantId,
            @Param("postId") long postId,
            @Param("cooperationId") long cooperationId,
            @Param("unitId") long unitId);

    /** 在房源锁保护下选择最后有效触达，同时间按触达主键倒序。 */
    @Select(
            """
            SELECT t.id touch_id, t.post_id, c.id cooperation_id, c.creator_user_id,
                   c.arrival_fen, c.deal_fen, c.rules_version
            FROM promotion_touch t JOIN cooperation c ON c.id=t.cooperation_id
            JOIN community_post p ON p.id=t.post_id JOIN app_user a ON a.id=c.creator_user_id
            WHERE t.tenant_user_id=#{tenantId} AND t.unit_id=#{unitId}
              AND t.created_at>=UTC_TIMESTAMP(3)-INTERVAL 60 DAY
              AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3)
              AND p.status='PUBLIC' AND a.enabled=TRUE AND c.creator_user_id<>#{tenantId}
            ORDER BY t.created_at DESC, t.id DESC LIMIT 1
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    PromotionSourceRecord latest(@Param("unitId") long unitId, @Param("tenantId") long tenantId);
}
