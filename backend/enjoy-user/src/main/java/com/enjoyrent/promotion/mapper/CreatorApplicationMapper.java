package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.CreatorApplicationRecord;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface CreatorApplicationMapper {
    String APPLICATION = "SELECT a.*, u.username FROM creator_application a JOIN app_user u ON u.id=a.applicant_user_id ";
    /** 所有申请写入口按申请人串行，首次提交时也有稳定的可锁行。 */
    @Select("SELECT id FROM app_user WHERE id=#{userId} FOR UPDATE")
    Long lockApplicant(long userId);

    @Select("SELECT COUNT(*) FROM user_role WHERE user_id=#{userId} AND role='CREATOR'")
    int hasCreatorRole(long userId);

    @Select(APPLICATION + "WHERE a.applicant_user_id=#{userId} ORDER BY a.id DESC LIMIT 1")
    CreatorApplicationRecord latest(long userId);

    @Select(APPLICATION + "WHERE a.applicant_user_id=#{userId} AND a.request_id=#{requestId}")
    CreatorApplicationRecord byRequest(@Param("userId") long userId, @Param("requestId") String requestId);

    @Select(APPLICATION + "WHERE a.id=#{id}")
    CreatorApplicationRecord find(long id);

    @Select("SELECT applicant_user_id FROM creator_application WHERE id=#{id}")
    Long applicant(long id);

    @Insert("""
            INSERT INTO creator_application(applicant_user_id,request_id,display_name,bio,sample_type,post_id,
                sample_title,sample_body,photo_ids_json,draft_title,draft_body,agree_rules,rules_version)
            VALUES(#{applicantUserId},#{requestId},#{displayName},#{bio},#{sampleType},#{postId},
                #{sampleTitle},#{sampleBody},#{photoIdsJson},#{draftTitle},#{draftBody},TRUE,#{rulesVersion})
            """)
    @Options(useGeneratedKeys=true, keyProperty="id", keyColumn="id")
    int insert(CreatorApplicationRecord application);

    @Update("""
            UPDATE creator_application SET status=#{status},reviewer_user_id=#{reviewer},review_reason=#{reason},
                reviewed_at=CURRENT_TIMESTAMP(3) WHERE id=#{id} AND status='PENDING'
            """)
    int decide(@Param("id") long id, @Param("status") String status, @Param("reviewer") long reviewer,
               @Param("reason") String reason);

    @Select(APPLICATION + "WHERE a.status=#{status} ORDER BY a.id DESC LIMIT #{size} OFFSET #{offset}")
    List<CreatorApplicationRecord> queue(@Param("status") String status, @Param("size") int size, @Param("offset") int offset);

    @Select("SELECT COUNT(*) FROM creator_application WHERE status=#{status}")
    long countQueue(String status);

}
