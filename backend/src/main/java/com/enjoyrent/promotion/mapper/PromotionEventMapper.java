package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.EventParticipants;
import com.enjoyrent.promotion.model.OperationEventRecord;

import org.apache.ibatis.annotations.*;

/** 业务审计和通知的数据访问接口，负责事件落库、固定类型的参与人查询及站内通知写入。接收者选择由业务服务控制。 */
@Mapper
public interface PromotionEventMapper {

    /** 保存实际操作主体与业务动作并回填事件主键。 */
    @Insert(
            """
INSERT INTO operation_event(actor_user_id, actor_kind, subject_type, subject_id, action, detail)
VALUES(#{actorUserId}, #{actorKind}, #{subjectType}, #{subjectId}, #{action}, #{detail})
""")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(OperationEventRecord record);

    /** 按固定类型查询事件双方，不拼接客户端提供的表名。 */
    @Select(
            """
<script>
<choose>
    <when test="type == 'COOPERATION'">
        SELECT owner_user_id first_user, creator_user_id second_user FROM cooperation WHERE id=#{id}
    </when>
    <when test="type == 'BOOKING'">
        SELECT owner_user_id first_user, tenant_user_id second_user FROM booking WHERE id=#{id}
    </when>
    <when test="type == 'INTENT'">
        SELECT owner_user_id first_user, tenant_user_id second_user FROM lease_intent WHERE id=#{id}
    </when>
    <when test="type == 'REWARD'">
        SELECT owner_user_id first_user, creator_user_id second_user FROM reward_claim WHERE id=#{id}
    </when>
    <when test="type == 'CONTRACT'">
        SELECT owner_user_id first_user, tenant_user_id second_user FROM lease_contract WHERE id=#{id}
    </when>
    <when test="type == 'RENT_BILL'">
        SELECT c.owner_user_id first_user, c.tenant_user_id second_user
        FROM rent_bill b JOIN lease_contract c ON c.id=b.contract_id WHERE b.id=#{id}
    </when>
    <otherwise>SELECT NULL first_user, NULL second_user WHERE FALSE</otherwise>
</choose>
</script>
""")
    EventParticipants participants(@Param("type") String type, @Param("id") long id);

    /** 在调用方业务事务中保存接收者通知。 */
    @Insert(
            """
            INSERT INTO notification(user_id, event_id, title, subject_type, subject_id)
            VALUES(#{userId}, #{eventId}, #{title}, #{type}, #{subjectId})
            """)
    int notify(
            @Param("userId") long userId,
            @Param("eventId") long eventId,
            @Param("title") String title,
            @Param("type") String type,
            @Param("subjectId") long subjectId);
}
