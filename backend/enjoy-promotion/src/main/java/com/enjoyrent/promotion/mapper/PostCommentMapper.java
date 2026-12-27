package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.PostCommentRecord;
import com.enjoyrent.promotion.model.PublicAuthorRecord;
import com.enjoyrent.promotion.model.SocialCounts;

import org.apache.ibatis.annotations.*;

import java.util.List;

/** 社区评论和互动的数据访问接口，负责评论、回复、软删除、点赞及公开资料查询。写入前的帖子锁与权限判断由业务服务执行。 */
@Mapper
public interface PostCommentMapper {

    String COMMENT_SELECT =
            """
SELECT c.*, u.username, COALESCE(p.display_name, u.username) display_name, COALESCE(p.bio, '') bio, p.avatar_file_id,
       tu.username reply_to_username,
       (SELECT COUNT(*) FROM community_comment_like l WHERE l.comment_id=c.id) like_count,
       EXISTS(SELECT 1 FROM community_comment_like l
              WHERE l.comment_id=c.id AND l.user_id=#{viewer}) liked
FROM community_post_comment c JOIN author_card u ON u.id=c.author_user_id
LEFT JOIN author_card p ON p.id=u.id
LEFT JOIN community_post_comment target ON target.id=c.reply_to_comment_id AND target.deleted=FALSE
LEFT JOIN author_card tu ON tu.id=target.author_user_id
""";

    /** 聚合公开计数和访问者点赞收藏状态，匿名使用不可能存在的账号标识。 */
    @Select(
            """
            SELECT (SELECT COUNT(*) FROM community_post_like WHERE post_id=#{postId}) like_count,
                   (SELECT COUNT(*) FROM post_favorite WHERE post_id=#{postId}) favorite_count,
                   (SELECT COUNT(*) FROM community_post_comment
                    WHERE post_id=#{postId} AND deleted=FALSE) comment_count,
                   EXISTS(SELECT 1 FROM community_post_like
                          WHERE post_id=#{postId} AND user_id=#{viewer}) liked,
                   EXISTS(SELECT 1 FROM post_favorite
                          WHERE post_id=#{postId} AND user_id=#{viewer}) favorited
            """)
    SocialCounts social(@Param("postId") long postId, @Param("viewer") long viewer);

    /** 幂等增加帖子点赞关系。 */
    @Insert(
            """
            INSERT INTO community_post_like(post_id,user_id)
            SELECT #{postId},#{userId} WHERE NOT EXISTS (
                SELECT 1 FROM community_post_like WHERE post_id=#{postId} AND user_id=#{userId})
            """)
    int likePost(@Param("postId") long postId, @Param("userId") long userId);

    /** 删除本人帖子点赞关系。 */
    @Delete("DELETE FROM community_post_like WHERE post_id=#{postId} AND user_id=#{userId}")
    int unlikePost(@Param("postId") long postId, @Param("userId") long userId);

    /** 读取启用账号的最小公开资料。 */
    @Select(
            """
SELECT u.id, u.username, COALESCE(p.display_name, u.username) display_name, COALESCE(p.bio, '') bio, p.avatar_file_id
FROM author_card u LEFT JOIN author_card p ON p.id=u.id
WHERE u.id=#{userId} AND u.enabled=TRUE
""")
    PublicAuthorRecord profile(long userId);

    /** 按主键升序分页读取未删除评论和当前访问者状态。 */
    @Select(
            COMMENT_SELECT
                    + " WHERE c.post_id=#{postId} AND c.deleted=FALSE"
                    + " ORDER BY c.id ASC LIMIT #{size} OFFSET #{offset}")
    List<PostCommentRecord> comments(
            @Param("postId") long postId,
            @Param("viewer") long viewer,
            @Param("size") int size,
            @Param("offset") int offset);

    /** 统计未删除评论，与分页保持一致。 */
    @Select("SELECT COUNT(*) FROM community_post_comment WHERE post_id=#{postId} AND deleted=FALSE")
    long commentCount(long postId);

    /** 查询原始幂等评论，包括已经软删除的记录。 */
    @Select(
            """
            SELECT * FROM community_post_comment
            WHERE post_id=#{postId} AND author_user_id=#{userId} AND request_id=#{requestId}
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    PostCommentRecord request(
            @Param("postId") long postId,
            @Param("userId") long userId,
            @Param("requestId") String requestId);

    /** 读取同一帖子下未删除的目标评论。 */
    @Select(
            "SELECT * FROM community_post_comment WHERE id=#{id} AND post_id=#{postId} AND"
                + " deleted=FALSE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    PostCommentRecord find(@Param("postId") long postId, @Param("id") long id);

    /** 保存评论及回复关联并回填主键。 */
    @Insert(
            """
INSERT INTO community_post_comment(post_id, author_user_id, body, request_id, reply_to_comment_id)
VALUES(#{postId}, #{authorUserId}, #{body}, #{requestId}, #{replyToCommentId})
""")
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn="id")
    int insert(PostCommentRecord record);

    /** 读取已保存评论的公开视图字段。 */
    @Select(COMMENT_SELECT + " WHERE c.id=#{id}")
    PostCommentRecord read(@Param("id") long id, @Param("viewer") long viewer);

    /** 幂等建立评论点赞关系。 */
    @Insert(
            """
            INSERT INTO community_comment_like(comment_id, user_id) VALUES(#{commentId}, #{userId})
            ON DUPLICATE KEY UPDATE user_id=user_id
            """)
    @Insert(databaseId="postgresql",value=
            """
            INSERT INTO community_comment_like(comment_id, user_id) VALUES(#{commentId}, #{userId})
            ON CONFLICT(comment_id,user_id) DO NOTHING
            """)
    int likeComment(@Param("commentId") long commentId, @Param("userId") long userId);

    /** 删除本人评论点赞关系。 */
    @Delete(
            "DELETE FROM community_comment_like WHERE comment_id=#{commentId} AND"
                + " user_id=#{userId}")
    int unlikeComment(@Param("commentId") long commentId, @Param("userId") long userId);

    /** 软删除评论，保留回复关联及幂等请求。 */
    @Update("UPDATE community_post_comment SET deleted=TRUE WHERE id=#{id}")
    int delete(long id);
}
