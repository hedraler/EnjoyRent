package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.CommunityPostRecord;
import com.enjoyrent.promotion.model.CreatorApplicationRecord;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface CreatorApplicationMapper {
    String APPLICATION = "SELECT a.*, u.username FROM creator_application a JOIN app_user u ON u.id=a.applicant_user_id ";
    String OWN_POSTS = " FROM community_post WHERE author_user_id=#{userId} AND status='PUBLIC' AND cooperation_id IS NULL ";
    String TITLE_FILTER = " AND LOCATE(#{query},title)>0 ";
    String SAMPLE_COLUMNS = "SELECT id,title,body,photo_ids_json,created_at";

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
    @Options(useGeneratedKeys=true, keyProperty="id")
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

    @Select(SAMPLE_COLUMNS + OWN_POSTS + TITLE_FILTER + "ORDER BY id DESC LIMIT #{size} OFFSET #{offset}")
    List<CommunityPostRecord> posts(@Param("userId") long userId, @Param("query") String query,
                                    @Param("size") int size, @Param("offset") int offset);

    @Select("SELECT COUNT(*)" + OWN_POSTS + TITLE_FILTER)
    long countPosts(@Param("userId") long userId, @Param("query") String query);

    /** 提交时验证作者、公开状态与普通帖类型，并固定该版本作为审核材料。 */
    @Select(SAMPLE_COLUMNS + OWN_POSTS + "AND id=#{postId} FOR SHARE")
    CommunityPostRecord lockSample(@Param("userId") long userId, @Param("postId") long postId);
}
