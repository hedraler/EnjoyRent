package com.enjoyrent.promotion.mapper;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.promotion.model.CooperationRecord;
import com.enjoyrent.promotion.model.CreatorManagementRecord.*;
import com.enjoyrent.promotion.dto.CreatorManagementContracts.RewardSummary;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 固定筛选白名单、参数绑定及本人身份约束；筛选先于分页，汇总不取当前页小计。 */
@Mapper
public interface CreatorManagementMapper {
    String CONTENT = """
        WHERE p.author_user_id=#{userId}
        <if test="kind == 'normal'">AND p.cooperation_id IS NULL</if>
        <if test="kind == 'promotion'">AND p.cooperation_id IS NOT NULL</if>
        <if test="keyword != ''">AND (POSITION(#{keyword} IN p.title)>0 OR CAST(p.id AS CHAR)=#{keyword})</if>
        <if test="days > 0">AND p.created_at >= CURRENT_TIMESTAMP(3)-INTERVAL #{days} DAY</if>
        """;
    String CONTENT_PG = """
        WHERE p.author_user_id=#{userId}
        <if test="kind == 'normal'">AND p.cooperation_id IS NULL</if>
        <if test="kind == 'promotion'">AND p.cooperation_id IS NOT NULL</if>
        <if test="keyword != ''">AND (POSITION(#{keyword} IN p.title)>0 OR CAST(p.id AS text)=#{keyword})</if>
        <if test="days > 0">AND p.created_at >= statement_timestamp()-#{days} * interval '1 day'</if>
        """;

    /** 按作者、内容类型、关键词和时间范围筛选帖子，分组统计各可见状态的数量。 */
    @Select("<script>SELECT p.status,COUNT(*) count FROM community_post p " + CONTENT + " GROUP BY p.status</script>")
    @Select(databaseId="postgresql",value="<script>SELECT p.status,COUNT(*) count FROM community_post p " + CONTENT_PG + " GROUP BY p.status</script>")
    List<Count> contentCounts(long userId, String kind, String keyword, int days);

    /** 按编号倒序分页读取本人帖子，附原帖配图数、点赞数、收藏数及未删除评论数。 */
    @Select("<script>SELECT " + CommunityPostMapper.CREATOR_FIELDS
            + ", JSON_LENGTH(p.photo_ids_json) photo_count "
            + CommunityPostMapper.PAGE_FROM + CONTENT + """
            <if test="status != 'all'">AND p.status=#{status}</if>
            ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}</script>
            """)
    @Select(databaseId="postgresql",value="<script>SELECT " + CommunityPostMapper.CREATOR_FIELDS
            + ", jsonb_array_length(p.photo_ids_json) photo_count "
            + CommunityPostMapper.PAGE_FROM + CONTENT_PG + """
            <if test="status != 'all'">AND p.status=#{status}</if>
            ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}</script>
            """)
    List<Content> content(
            long userId, String kind, String status, String keyword, int days, int size, int offset);

    String COOP_STATUS = "CASE WHEN c.status IN ('ACTIVE','PENDING') AND c.expires_at &lt;= CURRENT_TIMESTAMP(3) THEN 'EXPIRED' ELSE c.status END";
    String COOP = """
        FROM cooperation c JOIN unit_card u ON u.id=c.unit_id
        JOIN listing_card p ON p.id=u.property_id
        JOIN listing_card v ON v.id=p.id AND v.revision_number=p.revision_number
        JOIN author_card a ON a.id=c.owner_user_id WHERE c.creator_user_id=#{userId}
        <if test="keyword != ''">AND (CAST(c.unit_id AS CHAR)=#{keyword} OR POSITION(#{keyword} IN a.username)>0
          OR (p.status='APPROVED' AND p.published=TRUE AND POSITION(#{keyword} IN v.snapshot_json->>'$.input.title')>0))</if>
        """;
    String COOP_PG = """
        FROM cooperation c JOIN unit_card u ON u.id=c.unit_id
        JOIN listing_card p ON p.id=u.property_id
        JOIN listing_card v ON v.id=p.id AND v.revision_number=p.revision_number
        JOIN author_card a ON a.id=c.owner_user_id WHERE c.creator_user_id=#{userId}
        <if test="keyword != ''">AND (CAST(c.unit_id AS text)=#{keyword} OR POSITION(#{keyword} IN a.username)>0
          OR (p.status='APPROVED' AND p.published=TRUE AND POSITION(#{keyword} IN (v.snapshot_json #>> '{input,title}'))>0))</if>
        """;

    /** 按当前有效状态统计本人的合作数量，将超过截止时间的待确认及生效合作归为已过期。 */
    @Select("<script>SELECT " + COOP_STATUS + " status,COUNT(*) count " + COOP + " GROUP BY " + COOP_STATUS + "</script>")
    @Select(databaseId="postgresql",value="<script>SELECT " + COOP_STATUS + " status,COUNT(*) count " + COOP_PG + " GROUP BY " + COOP_STATUS + "</script>")
    List<Count> cooperationCounts(long userId, String keyword);

    /** 统计关键词匹配且在未来三天内到期的生效合作。 */
    @Select("<script>SELECT COUNT(*) " + COOP + " AND c.status='ACTIVE' AND c.expires_at>CURRENT_TIMESTAMP(3) AND c.expires_at &lt;= CURRENT_TIMESTAMP(3)+INTERVAL 3 DAY</script>")
    @Select(databaseId="postgresql",value="<script>SELECT COUNT(*) " + COOP_PG + " AND c.status='ACTIVE' AND c.expires_at>statement_timestamp() AND c.expires_at &lt;= statement_timestamp()+interval '3 day'</script>")
    long expiringCount(long userId, String keyword);

    /** 分页返回本人完整报价，支持按实际状态、已结束范围或三天内即将到期筛选。 */
    @Select("<script>SELECT c.* " + COOP + """
        <choose>
          <when test="status == 'ended'">AND (""" + COOP_STATUS + """
          ) NOT IN ('PENDING','ACTIVE')</when>
          <when test="status == 'expiring'">AND c.status='ACTIVE' AND c.expires_at>CURRENT_TIMESTAMP(3) AND c.expires_at &lt;= CURRENT_TIMESTAMP(3)+INTERVAL 3 DAY</when>
          <when test="status != 'all'">AND (""" + COOP_STATUS + """
          )=#{status}</when>
        </choose>
        ORDER BY c.id DESC LIMIT #{size} OFFSET #{offset}</script>
        """)
    @Select(databaseId="postgresql",value="<script>SELECT c.* " + COOP_PG + """
        <choose>
          <when test="status == 'ended'">AND (""" + COOP_STATUS + """
          ) NOT IN ('PENDING','ACTIVE')</when>
          <when test="status == 'expiring'">AND c.status='ACTIVE' AND c.expires_at>statement_timestamp() AND c.expires_at &lt;= statement_timestamp()+interval '3 day'</when>
          <when test="status != 'all'">AND (""" + COOP_STATUS + """
          )=#{status}</when>
        </choose>
        ORDER BY c.id DESC LIMIT #{size} OFFSET #{offset}</script>
        """)
    List<CooperationRecord> cooperations(long userId, String status, String keyword, int size, int offset);

    /** 精确读取该创作者在指定出租对象上仍未到期的待确认或有效报价。 */
    @Select("""
            SELECT * FROM cooperation WHERE creator_user_id=#{userId} AND unit_id=#{unitId}
            AND status IN ('PENDING','ACTIVE') AND expires_at>CURRENT_TIMESTAMP(3)
            ORDER BY id DESC LIMIT 1
            """)
    CooperationRecord currentCooperation(long userId, long unitId);

    /** 沿用发现页的历史合作条件，未被房东接受过的申请不计入历史。 */
    @Select("""
            SELECT EXISTS(SELECT 1 FROM cooperation WHERE creator_user_id=#{userId}
            AND unit_id=#{unitId} AND accepted_at IS NOT NULL)
            """)
    boolean previouslyCooperated(long userId, long unitId);

    /** 读取房东账号名，供创作者核对合作对应的出租方。 */
    @Select("SELECT username FROM author_card WHERE id=#{userId}")
    String username(long userId);
}
