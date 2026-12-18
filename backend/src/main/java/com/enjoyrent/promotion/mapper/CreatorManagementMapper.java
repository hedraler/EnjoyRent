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
        <if test="keyword != ''">AND (LOCATE(#{keyword},p.title)>0 OR CAST(p.id AS CHAR)=#{keyword})</if>
        <if test="days > 0">AND p.created_at >= UTC_TIMESTAMP(3)-INTERVAL #{days} DAY</if>
        """;

    /** 按作者、内容类型、关键词和时间范围筛选帖子，分组统计各可见状态的数量。 */
    @Select("<script>SELECT p.status,COUNT(*) count FROM community_post p " + CONTENT + " GROUP BY p.status</script>")
    List<Count> contentCounts(long userId, String kind, String keyword, int days);

    /** 按编号倒序分页读取本人帖子，附原帖配图数、点赞数、收藏数及未删除评论数。 */
    @Select("<script>SELECT " + CommunityPostMapper.CREATOR_FIELDS
            + ", JSON_LENGTH(p.photo_ids_json) photo_count "
            + CommunityPostMapper.PAGE_FROM + CONTENT + """
            <if test="status != 'all'">AND p.status=#{status}</if>
            ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}</script>
            """)
    List<Content> content(
            long userId, String kind, String status, String keyword, int days, int size, int offset);

    String COOP_STATUS = "CASE WHEN c.status IN ('ACTIVE','PENDING') AND c.expires_at &lt;= UTC_TIMESTAMP(3) THEN 'EXPIRED' ELSE c.status END";
    String COOP = """
        FROM cooperation c JOIN rental_unit u ON u.id=c.unit_id
        JOIN rental_property p ON p.id=u.property_id
        JOIN property_revision v ON v.property_id=p.id AND v.revision_number=p.revision_number
        JOIN app_user a ON a.id=c.owner_user_id WHERE c.creator_user_id=#{userId}
        <if test="keyword != ''">AND (CAST(c.unit_id AS CHAR)=#{keyword} OR LOCATE(#{keyword},a.username)>0
          OR (p.status='APPROVED' AND p.published=TRUE AND LOCATE(#{keyword},v.snapshot_json->>'$.input.title')>0))</if>
        """;

    /** 按当前有效状态统计本人的合作数量，将超过截止时间的待确认及生效合作归为已过期。 */
    @Select("<script>SELECT " + COOP_STATUS + " status,COUNT(*) count " + COOP + " GROUP BY " + COOP_STATUS + "</script>")
    List<Count> cooperationCounts(long userId, String keyword);

    /** 统计关键词匹配且在未来三天内到期的生效合作。 */
    @Select("<script>SELECT COUNT(*) " + COOP + " AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND c.expires_at &lt;= UTC_TIMESTAMP(3)+INTERVAL 3 DAY</script>")
    long expiringCount(long userId, String keyword);

    /** 分页返回本人完整报价，支持按实际状态、已结束范围或三天内即将到期筛选。 */
    @Select("<script>SELECT c.* " + COOP + """
        <choose>
          <when test="status == 'ended'">AND (""" + COOP_STATUS + """
          ) NOT IN ('PENDING','ACTIVE')</when>
          <when test="status == 'expiring'">AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND c.expires_at &lt;= UTC_TIMESTAMP(3)+INTERVAL 3 DAY</when>
          <when test="status != 'all'">AND (""" + COOP_STATUS + """
          )=#{status}</when>
        </choose>
        ORDER BY c.id DESC LIMIT #{size} OFFSET #{offset}</script>
        """)
    List<CooperationRecord> cooperations(long userId, String status, String keyword, int size, int offset);

    /** 精确读取该创作者在指定出租对象上仍未到期的待确认或有效报价。 */
    @Select("""
            SELECT * FROM cooperation WHERE creator_user_id=#{userId} AND unit_id=#{unitId}
            AND status IN ('PENDING','ACTIVE') AND expires_at>UTC_TIMESTAMP(3)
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
        + "b.property_snapshot_json->>'$.input.title' property_title,b.property_id,b.unit_id," + BusinessStore.REWARD_VERSION;

    /** 根据奖励类型和关键词按展示状态统计本人奖励，有冲正记录时单独归入已冲正。 */
    @Select("<script>SELECT " + REWARD_STATUS + " status,COUNT(*) count " + REWARD + REWARD_FILTER + " GROUP BY " + REWARD_STATUS + "</script>")
    List<Count> rewardCounts(long userId, String kind, String keyword);

    /** 统计创作者全部奖励的分类净额，从已结算金额中排除冲正记录，不受列表筛选影响。 */
    @Select("""
        SELECT COALESCE(SUM(CASE WHEN r.status='SETTLED' AND v.reward_id IS NULL THEN r.net_fen ELSE 0 END),0) settled_net_fen,
        COALESCE(SUM(CASE WHEN r.status='WAITING' THEN r.net_fen ELSE 0 END),0) waiting_net_fen,
        COALESCE(SUM(CASE WHEN r.status='DISPUTED' THEN r.net_fen ELSE 0 END),0) disputed_net_fen
        """ + REWARD)
    RewardSummary rewardSummary(long userId);

    /** 按当前创作者、类型、状态和关键词分页读取奖励及对应的预约快照、冲正信息。 */
    @Select("<script>SELECT " + REWARD_FIELDS + REWARD + REWARD_FILTER
        + "<if test=\"status != 'all'\">AND (" + REWARD_STATUS + ")=#{status}</if> ORDER BY r.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Reward> rewards(long userId, String kind, String status, String keyword, int size, int offset);

    /** 同时限定奖励编号和创作者账号，读取本人单笔收益及最新异议版本。 */
    @Select("SELECT " + REWARD_FIELDS + REWARD + " AND r.id=#{id}")
    Reward reward(long userId, long id);
}
