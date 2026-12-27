package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.CooperationRecord;

import org.apache.ibatis.annotations.*;

import java.time.Instant;
import java.util.List;

/** 推广合作的数据访问接口，负责报价持久化、幂等请求查询、状态变更及本人分页。锁后重读会刷新会话缓存。 */
@Mapper
public interface CooperationMapper {

    @Select("""
        <script>SELECT * FROM cooperation WHERE owner_user_id=#{owner} AND id IN
        <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach></script>
        """)
    List<CooperationRecord> ownerQuotes(@Param("owner") long owner,@Param("ids") List<Long> ids);

    String PERSONAL_FILTER =
            """
            FROM cooperation
            WHERE
            <choose>
                <when test="perspective == 'owner'">owner_user_id=#{userId}</when>
                <when test="perspective == 'creator'">creator_user_id=#{userId}</when>
                <otherwise>(owner_user_id=#{userId} OR creator_user_id=#{userId})</otherwise>
            </choose>
            """;

    /** 重新读取合作记录，不复用加锁前已缓存的状态。 */
    @Select("SELECT * FROM cooperation WHERE id=#{id}")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    CooperationRecord find(long id);

    /** 在接受事务内共享锁定仍启用的创作者账号，与账号停用和产权身份授予按同一行串行。 */
    @Select("SELECT id FROM author_card WHERE id=#{userId} AND enabled=TRUE FOR SHARE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long lockEnabledCreator(@Param("userId") long userId);

    /** 原号重试只读已提交结果，目标单元后续下架或已出租也不改变原报价。 */
    @Select("SELECT * FROM cooperation WHERE creator_user_id=#{userId} AND request_id=#{requestId}")
    CooperationRecord request(@Param("userId") long userId, @Param("requestId") String requestId);

    /** 在持有房源锁后以当前读查询本人幂等请求。 */
    @Select(
            "SELECT * FROM cooperation WHERE creator_user_id=#{userId} AND request_id=#{requestId}"
                + " FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    CooperationRecord lockRequest(
            @Param("userId") long userId, @Param("requestId") String requestId);

    /** 将同一对象和创作者已经到期的授权关闭，便于后续重新申请。 */
    @Update(
            """
            UPDATE cooperation SET status='EXPIRED', version=version+1
            WHERE unit_id=#{unitId} AND creator_user_id=#{userId}
              AND status IN ('PENDING', 'ACTIVE') AND expires_at<=#{at}
            """)
    int expire(@Param("unitId") long unitId, @Param("userId") long userId, @Param("at") Instant at);

    /** 列出指定单元与创作者之间已到期但状态仍为生效的授权编号，供更新前识别受影响的合作。 */
    @Select("""
            SELECT id FROM cooperation WHERE unit_id=#{unitId} AND creator_user_id=#{userId}
              AND status='ACTIVE' AND expires_at<=#{at}
            """)
    List<Long> expiredActive(@Param("unitId") long unitId,@Param("userId") long userId,@Param("at") Instant at);

    /** 统计尚待处理或已接受的报价，业务服务据此阻止重复合作。 */
    @Select(
            """
            SELECT COUNT(*) FROM cooperation WHERE unit_id=#{unitId} AND creator_user_id=#{userId}
              AND status IN ('PENDING', 'ACTIVE')
            """)
    long activeCount(@Param("unitId") long unitId, @Param("userId") long userId);

    /** 保存服务器确定的报价内容并回填合作主键。 */
    @Insert(
            """
            INSERT INTO cooperation(unit_id, owner_user_id, creator_user_id, arrival_fen, deal_fen,
                                    rules_version, expires_at, request_id)
            VALUES(#{unitId}, #{ownerUserId}, #{creatorUserId}, #{arrivalFen}, #{dealFen},
                   #{rulesVersion}, #{expiresAt}, #{requestId})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn="id")
    int insert(CooperationRecord record);

    /** 更新房东决定并递增版本；调用方已经取得房源锁并检查状态。 */
    @Update(
            """
UPDATE cooperation SET status=#{status}, reason=#{reason}, accepted_at=#{acceptedAt}, version=version+1
WHERE id=#{id}
""")
    int decide(
            @Param("id") long id,
            @Param("status") String status,
            @Param("reason") String reason,
            @Param("acceptedAt") Instant acceptedAt);

    /** 撤销授权并保留原因及新版本。 */
    @Update(
            "UPDATE cooperation SET status='REVOKED', reason=#{reason}, version=version+1 WHERE"
                + " id=#{id}")
    int revoke(@Param("id") long id, @Param("reason") String reason);

    /** 按已校验的本人视角分页，字段分支由固定SQL决定。 */
    @Select(
            "<script>SELECT * "
                    + PERSONAL_FILTER
                    + " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<CooperationRecord> personal(
            @Param("userId") long userId,
            @Param("perspective") String perspective,
            @Param("size") int size,
            @Param("offset") int offset);

    /** 使用与本人分页完全相同的条件计数。 */
    @Select("<script>SELECT COUNT(*) " + PERSONAL_FILTER + "</script>")
    long personalCount(@Param("userId") long userId, @Param("perspective") String perspective);
}
