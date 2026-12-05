package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.CommunityPostRecord;
import com.enjoyrent.promotion.model.PostRegionRecord;

import org.apache.ibatis.annotations.*;

import java.util.List;

/** 社区帖子及普通帖地区的数据访问接口，负责内容读写、公开状态行锁和分页。作者权限与卡片有效性由服务校验。 */
@Mapper
public interface CommunityPostMapper {

    String BROWSE_FILTER =
            """
            FROM community_post WHERE status='PUBLIC'
              AND (#{keyword}='' OR LOCATE(#{keyword}, title)>0 OR LOCATE(#{keyword}, body)>0)
            """;

    String AUTHOR_FILTER =
            """
            FROM community_post WHERE author_user_id=#{authorId}
            <if test="publicOnly">AND status='PUBLIC'</if>
            """;

    /** 读取帖子及公开账号名，并确保锁后的重读访问数据库。 */
    @Select(
            """
            SELECT p.*, u.username author_username FROM community_post p
            JOIN app_user u ON u.id=p.author_user_id WHERE p.id=#{id}
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    CommunityPostRecord find(long id);

    /** 在房源锁之后锁定帖子，与评论写入共用同一锁记录。 */
    @Select("SELECT * FROM community_post WHERE id=#{id} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    CommunityPostRecord lock(long id);

    /** 查询公开帖子的存在性，用于互动读取及来源重检。 */
    @Select("SELECT id FROM community_post WHERE id=#{id} AND status='PUBLIC'")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long publicId(long id);

    /** 以当前读锁定公开帖子，防止互动写入与隐藏竞态。 */
    @Select("SELECT id FROM community_post WHERE id=#{id} AND status='PUBLIC' FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long lockPublic(long id);

    /** 插入帖子并取得主键。 */
    @Insert(
            """
            INSERT INTO community_post(author_user_id, title, body, photo_ids_json, cooperation_id)
            VALUES(#{authorUserId}, #{title}, #{body}, #{photoIdsJson}, #{cooperationId})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(CommunityPostRecord record);

    /** 保存普通帖子的省市区，不覆盖合作卡片的房源地区。 */
    @Insert(
            """
            INSERT INTO post_region(post_id, province, city, district)
            VALUES(#{postId}, #{province}, #{city}, #{district})
            """)
    int insertRegion(
            @Param("postId") long postId,
            @Param("province") String province,
            @Param("city") String city,
            @Param("district") String district);

    /** 读取普通帖子独立保存的地区。 */
    @Select("SELECT * FROM post_region WHERE post_id=#{postId}")
    PostRegionRecord region(long postId);

    /** 隐藏帖子并递增版本，原内容及历史来源不删除。 */
    @Update("UPDATE community_post SET status='HIDDEN', version=version+1 WHERE id=#{id}")
    int hide(long id);

    /** 按标题及正文分页读取公开帖子标识。 */
    @Select("SELECT id " + BROWSE_FILTER + " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}")
    List<Long> browse(
            @Param("keyword") String keyword, @Param("size") int size, @Param("offset") int offset);

    /** 使用与公开列表相同的条件计数。 */
    @Select("SELECT COUNT(*) " + BROWSE_FILTER)
    long browseCount(@Param("keyword") String keyword);

    /** 分页读取作者内容，公开主页只查询公开帖子。 */
    @Select(
            "<script>SELECT id "
                    + AUTHOR_FILTER
                    + " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Long> byAuthor(
            @Param("authorId") long authorId,
            @Param("publicOnly") boolean publicOnly,
            @Param("size") int size,
            @Param("offset") int offset);

    /** 使用与作者列表相同的可见性条件计数。 */
    @Select("<script>SELECT COUNT(*) " + AUTHOR_FILTER + "</script>")
    long authorCount(@Param("authorId") long authorId, @Param("publicOnly") boolean publicOnly);
}
