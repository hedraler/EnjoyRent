package com.enjoyrent.owner.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.owner.model.OwnerApplication;
import org.apache.ibatis.annotations.*;

/** 房东申请的数据访问接口，提供申请持久化及申请人和审核记录锁。通过行锁与数据库唯一约束避免重复提交、重复审核。 */
@Mapper
public interface OwnerApplicationMapper extends BaseMapper<OwnerApplication> {
    /** 锁定已有申请人账号，串行化同账号的申请与审核。 */
    @Select("SELECT id FROM app_user WHERE id=#{id} AND enabled=TRUE FOR UPDATE")
    Long lockUser(long id);

    /** 锁定申请记录，审核状态必须在锁内重新判断。 */
    @Select("SELECT * FROM owner_application WHERE id=#{id} FOR UPDATE")
    OwnerApplication lock(long id);

    /** 查询仍需处理的身份或首套申请，包括待补首套材料的历史申请。 */
    @Select("""
            SELECT i.* FROM owner_application i LEFT JOIN owner_housing_application h ON h.identity_application_id=i.id
            WHERE i.applicant_user_id=#{user} AND (i.status='PENDING' OR (i.status='APPROVED' AND h.status='PENDING'))
            ORDER BY i.id DESC LIMIT 1
            """)
    OwnerApplication unfinished(long user);

    /** 出租草稿只能绑定本人经审核的产权材料与证载坐落；首套还要求同组身份通过。 */
    @Select("""
            SELECT h.id FROM owner_housing_application h LEFT JOIN owner_application i ON i.id=h.identity_application_id
            WHERE h.applicant_user_id=#{user} AND h.status='APPROVED' AND h.rental_property_id IS NULL
                AND (i.id IS NULL OR (i.status='APPROVED' AND i.applicant_user_id=h.applicant_user_id))
                AND BINARY h.property_location=BINARY #{location}
                AND CAST(JSON_UNQUOTE(JSON_EXTRACT(h.certificate_file_ids_json,'$[0]')) AS UNSIGNED)=#{proof}
            ORDER BY h.id LIMIT 1 FOR UPDATE
            """)
    @Select(databaseId="postgresql",value="""
            SELECT h.id FROM owner_housing_application h LEFT JOIN owner_application i ON i.id=h.identity_application_id
            WHERE h.applicant_user_id=#{user} AND h.status='APPROVED' AND h.rental_property_id IS NULL
                AND (i.id IS NULL OR (i.status='APPROVED' AND i.applicant_user_id=h.applicant_user_id))
                AND h.property_location=#{location}
                AND CAST(h.certificate_file_ids_json->>0 AS bigint)=#{proof}
            ORDER BY h.id LIMIT 1 FOR UPDATE OF h
            """)
    Long certifiedForListing(@Param("user") long user, @Param("proof") long proof, @Param("location") String location);

    /** 在创建出租草稿的事务内建立一对一关联。 */
    @Update("UPDATE owner_housing_application SET rental_property_id=#{property} WHERE id=#{housing} AND rental_property_id IS NULL")
    int bindListing(@Param("housing") long housing, @Param("property") long property);

    /** 获取已绑定的产权申请；迁移前的出租房源尚无对应记录。 */
    @Select("SELECT id FROM owner_housing_application WHERE rental_property_id=#{property}")
    Long certificationForProperty(long property);

    /** 查找账号已关联的稳定产权人身份。 */
    @Select("SELECT verified_owner_id FROM owner_profile WHERE user_id=#{userId}")
    Long verifiedOwner(long userId);

    /** 首套双审完成时，核对两位审核人此刻是否已关联申请人的核实身份。 */
    @Select("""
            SELECT COUNT(*) FROM owner_profile
            WHERE verified_owner_id=#{ownerId} AND user_id IN (#{identityReviewer},#{housingReviewer})
            """)
    int relatedReviewers(@Param("ownerId") long ownerId, @Param("identityReviewer") long identityReviewer,
                         @Param("housingReviewer") long housingReviewer);

    /** 为审核通过的账号建立身份关联。 */
    @Insert("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(#{userId},#{ownerId})")
    int link(@Param("userId") long userId, @Param("ownerId") long ownerId);

    /** 幂等授予OWNER角色，不允许请求指定其他角色。 */
    @Insert("INSERT INTO user_role(user_id,role) VALUES(#{userId},'OWNER') ON DUPLICATE KEY UPDATE role='OWNER'")
    @Insert(databaseId="postgresql",value="INSERT INTO user_role(user_id,role) VALUES(#{userId},'OWNER') ON CONFLICT(user_id,role) DO NOTHING")
    int grantOwner(long userId);
}
