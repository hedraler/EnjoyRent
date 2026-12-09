package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.DiscoveryFilter;
import com.enjoyrent.promotion.dto.PromotionContracts.UnitPostSummary;

import org.apache.ibatis.annotations.*;

import java.util.List;

/** 发现页及本人浏览记录的数据访问接口，负责有效推广帖筛选、分页计数和独立阅读状态持久化。阅读记录不生成推广触达。 */
@Mapper
public interface DiscoveryMapper {

    String FILTER =
            """
FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id
JOIN app_user a ON a.id=c.creator_user_id
JOIN rental_unit u ON u.id=c.unit_id JOIN rental_property h ON h.id=u.property_id
JOIN property_revision r ON r.property_id=h.id AND r.revision_number=h.revision_number
JOIN JSON_TABLE(r.snapshot_json, '$.units[*]'
     COLUMNS(unit_id BIGINT PATH '$.id', rent BIGINT PATH '$.monthlyRentFen' NULL ON EMPTY))
     current_unit ON current_unit.unit_id=u.id
WHERE p.status='PUBLIC'
  AND (JSON_LENGTH(p.photo_ids_json)>0
       OR JSON_LENGTH(JSON_EXTRACT(r.snapshot_json, '$.input.photoFileIds'))>0)
  AND c.status='ACTIVE' AND c.expires_at>UTC_TIMESTAMP(3) AND a.enabled=TRUE
  AND h.status='APPROVED' AND h.published=TRUE
  AND c.creator_user_id&lt;>h.owner_user_id
  AND NOT EXISTS(SELECT 1 FROM owner_profile o
      WHERE o.user_id=c.creator_user_id AND o.verified_owner_id=h.verified_owner_id)
  AND NOT EXISTS(SELECT 1 FROM lease_intent i WHERE i.unit_id=u.id AND i.status='ACTIVE')
<if test="filter.provinceSpecified">
    AND JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json, '$.input.province'))=#{filter.province}
</if>
<if test="filter.citySpecified">
    AND TRIM(TRAILING '市' FROM JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json, '$.input.city')))=#{filter.city}
</if>
<if test="filter.districtSpecified">
    AND JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json, '$.input.district'))=#{filter.district}
</if>
<if test="filter.keywordSpecified">
    AND (LOCATE(#{filter.keyword}, p.title)>0 OR LOCATE(#{filter.keyword}, p.body)>0)
</if>
<if test="filter.rentalMode != ''">AND h.rental_mode=#{filter.rentalMode}</if>
<if test="filter.minRentFen != null">AND current_unit.rent>=#{filter.minRentFen}</if>
<if test="filter.maxRentFen != null">AND current_unit.rent&lt;=#{filter.maxRentFen}</if>
""";

    /** 使用统一筛选条件在SQL分页前选择有效推广帖子。 */
    @Select(
            "<script>SELECT p.id "
                    + FILTER
                    + " ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Long> find(
            @Param("filter") DiscoveryFilter filter,
            @Param("size") int size,
            @Param("offset") int offset);

    /** 使用与结果查询相同的条件计数。 */
    @Select("<script>SELECT COUNT(*) " + FILTER + "</script>")
    long count(@Param("filter") DiscoveryFilter filter);

    String UNIT_POST_FILTER = """
            FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id
            JOIN app_user a ON a.id=p.author_user_id
            WHERE c.unit_id=#{unitId} AND p.status='PUBLIC'
            """;

    /** 按发布时间读取这个单元的帖子，合作结束后仍可阅读公开内容。 */
    @Select("""
            SELECT p.id, p.title, LEFT(p.body, 160) excerpt, a.username author_username, p.created_at,
                   COALESCE(JSON_VALUE(p.photo_ids_json, '$[0]' RETURNING SIGNED), #{propertyCover,jdbcType=BIGINT}) cover_file_id
            """ + UNIT_POST_FILTER + " ORDER BY p.created_at DESC, p.id DESC LIMIT #{size} OFFSET #{offset}")
    List<UnitPostSummary> unitPosts(@Param("unitId") long unitId, @Param("propertyCover") Long propertyCover,
                                    @Param("size") int size, @Param("offset") int offset);

    @Select("SELECT COUNT(*) " + UNIT_POST_FILTER)
    long unitPostCount(@Param("unitId") long unitId);

    /** 幂等保存本人帖子阅读时间。 */
    @Insert(
            """
            INSERT INTO user_post_view(user_id, post_id) VALUES(#{userId}, #{postId})
            ON DUPLICATE KEY UPDATE viewed_at=CURRENT_TIMESTAMP(3)
            """)
    int viewPost(@Param("userId") long userId, @Param("postId") long postId);

    /** 幂等保存本人房源阅读时间。 */
    @Insert(
            """
            INSERT INTO user_property_view(user_id, property_id) VALUES(#{userId}, #{propertyId})
            ON DUPLICATE KEY UPDATE viewed_at=CURRENT_TIMESTAMP(3)
            """)
    int viewProperty(@Param("userId") long userId, @Param("propertyId") long propertyId);

    /** 查询当前访问者是否读过帖子。 */
    @Select("SELECT COUNT(*) FROM user_post_view WHERE user_id=#{userId} AND post_id=#{postId}")
    long postViews(@Param("userId") long userId, @Param("postId") long postId);

    /** 查询当前访问者是否读过房源。 */
    @Select(
            "SELECT COUNT(*) FROM user_property_view WHERE user_id=#{userId} AND"
                + " property_id=#{propertyId}")
    long propertyViews(@Param("userId") long userId, @Param("propertyId") long propertyId);
}
