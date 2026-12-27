package com.enjoyrent.booking.creator;

import com.enjoyrent.booking.creator.CreatorManagementRecord.*;
import com.enjoyrent.booking.creator.CreatorRewards.RewardSummary;
import com.enjoyrent.booking.service.TradeFacts;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface CreatorRewardMapper {
    String REWARD_STATUS = "CASE WHEN v.reward_id IS NOT NULL THEN 'REVERSED' ELSE r.status END";
    String REWARD = """
        FROM reward_claim r JOIN booking b ON b.id=r.booking_id
        LEFT JOIN reward_reversal v ON v.reward_id=r.id WHERE r.creator_user_id=#{userId}
        """;
    String REWARD_FILTER = """
        <if test="kind != 'all'">AND r.kind=#{kind}</if>
        <if test="keyword != ''">AND (CAST(r.id AS CHAR)=#{keyword} OR CAST(r.booking_id AS CHAR)=#{keyword}
          OR POSITION(#{keyword} IN b.property_snapshot_json->>'$.input.title')>0)</if>
        """;
    String REWARD_FILTER_PG = """
        <if test="kind != 'all'">AND r.kind=#{kind}</if>
        <if test="keyword != ''">AND (CAST(r.id AS text)=#{keyword} OR CAST(r.booking_id AS text)=#{keyword}
          OR POSITION(#{keyword} IN (b.property_snapshot_json #>> '{input,title}'))>0)</if>
        """;
    String REWARD_FIELDS = "r.id,r.booking_id,r.intent_id,r.kind,r.gross_fen,r.fee_fen,r.net_fen,"
        + REWARD_STATUS + " status,r.eligible_at,r.settled_at,v.created_at reversed_at,r.reason,v.reason reversal_reason,"
        + "b.property_snapshot_json->>'$.input.title' property_title,b.property_id,b.unit_id," + TradeFacts.REWARD_VERSION;
    String REWARD_FIELDS_PG = "r.id,r.booking_id,r.intent_id,r.kind,r.gross_fen,r.fee_fen,r.net_fen,"
        + REWARD_STATUS + " status,r.eligible_at,r.settled_at,v.created_at reversed_at,r.reason,v.reason reversal_reason,"
        + "(b.property_snapshot_json #>> '{input,title}') property_title,b.property_id,b.unit_id," + TradeFacts.REWARD_VERSION;

    /** 根据奖励类型和关键词按展示状态统计本人奖励，有冲正记录时单独归入已冲正。 */
    @Select("<script>SELECT " + REWARD_STATUS + " status,COUNT(*) count " + REWARD + REWARD_FILTER + " GROUP BY " + REWARD_STATUS + "</script>")
    @Select(databaseId="postgresql",value="<script>SELECT " + REWARD_STATUS + " status,COUNT(*) count " + REWARD + REWARD_FILTER_PG + " GROUP BY " + REWARD_STATUS + "</script>")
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
    @Select(databaseId="postgresql",value="<script>SELECT " + REWARD_FIELDS_PG + REWARD + REWARD_FILTER_PG
        + "<if test=\"status != 'all'\">AND (" + REWARD_STATUS + ")=#{status}</if> ORDER BY r.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Reward> rewards(long userId, String kind, String status, String keyword, int size, int offset);

    /** 同时限定奖励编号和创作者账号，读取本人单笔收益及最新异议版本。 */
    @Select("SELECT " + REWARD_FIELDS + REWARD + " AND r.id=#{id}")
    @Select(databaseId="postgresql",value="SELECT " + REWARD_FIELDS_PG + REWARD + " AND r.id=#{id}")
    Reward reward(long userId, long id);
}
