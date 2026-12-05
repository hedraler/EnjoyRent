package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.CreatorManagementRecord.*;
import com.enjoyrent.promotion.dto.CreatorManagementContracts.RewardSummary;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 固定筛选白名单、参数绑定及本人身份约束；筛选先于分页，汇总不取当前页小计。 */
@Mapper
public interface CreatorManagementMapper {
    String CONTENT = """
        FROM community_post p WHERE p.author_user_id=#{userId}
        <if test="kind == 'normal'">AND p.cooperation_id IS NULL</if>
        <if test="kind == 'promotion'">AND p.cooperation_id IS NOT NULL</if>
        <if test="keyword != ''">AND (LOCATE(#{keyword},p.title)>0 OR CAST(p.id AS CHAR)=#{keyword})</if>
        <if test="days > 0">AND p.created_at >= UTC_TIMESTAMP(3)-INTERVAL #{days} DAY</if>
        """;

    @Select("<script>SELECT p.status,COUNT(*) count " + CONTENT + " GROUP BY p.status</script>")
    List<Count> contentCounts(long userId, String kind, String keyword, int days);

    @Select("""
        <script>SELECT p.id,JSON_LENGTH(p.photo_ids_json) photo_count,
        (SELECT COUNT(*) FROM community_post_like l WHERE l.post_id=p.id) like_count,
        (SELECT COUNT(*) FROM post_favorite f WHERE f.post_id=p.id) favorite_count,
        (SELECT COUNT(*) FROM community_post_comment c WHERE c.post_id=p.id AND c.deleted=FALSE) comment_count
        """ + CONTENT + """
        <if test="status != 'all'">AND p.status=#{status}</if>
        ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}</script>
        """)
    List<Content> content(long userId, String kind, String status, String keyword, int days, int size, int offset);

    String COOP_STATUS = "CASE WHEN c.status IN ('ACTIVE','PENDING') AND c.expires_at &lt;= UTC_TIMESTAMP(3) THEN 'EXPIRED' ELSE c.status END";
    String COOP = """
        FROM cooperation c JOIN rental_unit u ON u.id=c.unit_id
        JOIN rental_property p ON p.id=u.property_id
        JOIN property_revision v ON v.property_id=p.id AND v.revision_number=p.revision_number
        JOIN app_user a ON a.id=c.owner_user_id WHERE c.creator_user_id=#{userId}
        <if test="keyword != ''">AND (CAST(c.unit_id AS CHAR)=#{keyword} OR LOCATE(#{keyword},a.username)>0
          OR (p.status='APPROVED' AND p.published=TRUE AND LOCATE(#{keyword},v.snapshot_json->>'$.input.title')>0))</if>
        """;

    @Select("<script>SELECT " + COOP_STATUS + " status,COUNT(*) count " + COOP + " GROUP BY " + COOP_STATUS + "</script>")
    List<Count> cooperationCounts(long userId, String keyword);

    @Select("<script>SELECT COUNT(*) " + COOP + " AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND c.expires_at &lt;= UTC_TIMESTAMP(3)+INTERVAL 3 DAY</script>")
    long expiringCount(long userId, String keyword);

    @Select("<script>SELECT c.id " + COOP + """
        <choose>
          <when test="status == 'ended'">AND (""" + COOP_STATUS + """
          ) NOT IN ('PENDING','ACTIVE')</when>
          <when test="status == 'expiring'">AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND c.expires_at &lt;= UTC_TIMESTAMP(3)+INTERVAL 3 DAY</when>
          <when test="status != 'all'">AND (""" + COOP_STATUS + """
          )=#{status}</when>
        </choose>
        ORDER BY c.id DESC LIMIT #{size} OFFSET #{offset}</script>
        """)
    List<Long> cooperations(long userId, String status, String keyword, int size, int offset);

    @Select("SELECT username FROM app_user WHERE id=#{userId}")
    String username(long userId);

    String REWARD_STATUS = "CASE WHEN v.reward_id IS NOT NULL THEN 'REVERSED' ELSE r.status END";
    String REWARD = """
        FROM reward_claim r JOIN booking b ON b.id=r.booking_id
        LEFT JOIN reward_reversal v ON v.reward_id=r.id WHERE r.creator_user_id=#{userId}
        """;
    String REWARD_FILTER = """
        <if test="kind != 'all'">AND r.kind=#{kind}</if>
        <if test="keyword != ''">AND (CAST(r.id AS CHAR)=#{keyword} OR CAST(r.booking_id AS CHAR)=#{keyword}
          OR LOCATE(#{keyword},b.property_snapshot_json->>'$.input.title')>0)</if>
        """;
    String REWARD_FIELDS = "r.id,r.booking_id,r.intent_id,r.kind,r.gross_fen,r.fee_fen,r.net_fen,"
        + REWARD_STATUS + " status,r.eligible_at,r.settled_at,v.created_at reversed_at,r.reason,v.reason reversal_reason,"
        + "b.property_snapshot_json->>'$.input.title' property_title,b.property_id,b.unit_id ";

    @Select("<script>SELECT " + REWARD_STATUS + " status,COUNT(*) count " + REWARD + REWARD_FILTER + " GROUP BY " + REWARD_STATUS + "</script>")
    List<Count> rewardCounts(long userId, String kind, String keyword);

    @Select("""
        SELECT COALESCE(SUM(CASE WHEN r.status='SETTLED' AND v.reward_id IS NULL THEN r.net_fen ELSE 0 END),0) settled_net_fen,
        COALESCE(SUM(CASE WHEN r.status='WAITING' THEN r.net_fen ELSE 0 END),0) waiting_net_fen,
        COALESCE(SUM(CASE WHEN r.status='DISPUTED' THEN r.net_fen ELSE 0 END),0) disputed_net_fen
        """ + REWARD)
    RewardSummary rewardSummary(long userId);

    @Select("<script>SELECT " + REWARD_FIELDS + REWARD + REWARD_FILTER
        + "<if test=\"status != 'all'\">AND (" + REWARD_STATUS + ")=#{status}</if> ORDER BY r.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Reward> rewards(long userId, String kind, String status, String keyword, int size, int offset);

    @Select("SELECT " + REWARD_FIELDS + REWARD + " AND r.id=#{id}")
    Reward reward(long userId, long id);
}
