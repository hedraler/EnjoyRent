package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.dto.PromotionContracts.UnitPostSummary;

import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface DiscoveryMapper {
    String UNIT_POST_FILTER = """
            FROM community_post p JOIN cooperation c ON c.id=p.cooperation_id
            JOIN author_card a ON a.id=p.author_user_id
            WHERE c.unit_id=#{unitId} AND p.status='PUBLIC'
            """;

    /** 按发布时间读取这个单元的帖子，合作结束后仍可阅读公开内容。 */
    @Select("""
            SELECT p.id, p.title, LEFT(p.body, 160) excerpt, a.username author_username, p.created_at,
                   COALESCE(JSON_VALUE(p.photo_ids_json, '$[0]' RETURNING SIGNED), #{propertyCover,jdbcType=BIGINT}) cover_file_id
            """ + UNIT_POST_FILTER + " ORDER BY p.created_at DESC, p.id DESC LIMIT #{size} OFFSET #{offset}")
    @Select(databaseId="postgresql",value="""
            SELECT p.id, p.title, LEFT(p.body, 160) excerpt, a.username author_username, p.created_at,
                   COALESCE(JSON_VALUE(p.photo_ids_json, '$[0]' RETURNING bigint), #{propertyCover,jdbcType=BIGINT}) cover_file_id
            """ + UNIT_POST_FILTER + " ORDER BY p.created_at DESC, p.id DESC LIMIT #{size} OFFSET #{offset}")
    List<UnitPostSummary> unitPosts(@Param("unitId") long unitId, @Param("propertyCover") Long propertyCover,
                                    @Param("size") int size, @Param("offset") int offset);

    /** 按关联帖子列表的公开条件统计单元帖子数，合作到期不影响仍公开的帖子。 */
    @Select("SELECT COUNT(*) " + UNIT_POST_FILTER)
    long unitPostCount(@Param("unitId") long unitId);
}
