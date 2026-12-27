package com.enjoyrent.promotion.service;

import org.springframework.beans.factory.annotation.Autowired;
import com.enjoyrent.promotion.ranking.PostRankEvents;
import static com.enjoyrent.common.business.BusinessRules.*;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PostCommentContracts.*;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.mapper.CommunityPostMapper;
import com.enjoyrent.promotion.mapper.PostCommentMapper;
import com.enjoyrent.promotion.model.PostCommentRecord;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.util.Objects;

/** 社区评论与互动业务服务，负责回复归属、点赞、软删除及公开作者内容。所有互动写入与帖子隐藏共用帖子锁，幂等请求不能改写原评论。 */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class PostCommentService {
    private final com.enjoyrent.promotion.Listings listings;

    private final PostCommentMapper mapper;
    private final CommunityPostMapper postMapper;
    private final CommunityPostService posts;
    @Autowired(required=false)
    private PostRankEvents rank;

    /** 返回公开计数，匿名不读取其他账号关系状态。 */
    @Transactional(readOnly = true)
    public Social social(long id, Long viewer) {
        requirePublic(id, false);
        var counts = mapper.social(id, viewer == null ? -1L : viewer);
        return new Social(
                counts.getLikeCount(),
                counts.getFavoriteCount(),
                counts.getCommentCount(),
                counts.getLiked(),
                counts.getFavorited());
    }

    /** 幂等设置或取消帖子点赞，写入前锁定公开帖子。 */
    public Social react(long id, boolean enabled, BusinessActor actor) {
        requirePublic(id, true);
        int changed = enabled ? mapper.likePost(id, actor.userId()) : mapper.unlikePost(id, actor.userId());
        if (changed == 1 && rank != null) rank.changed(id);
        return social(id, actor.userId());
    }

    /** 读取启用账号的公开资料，不暴露联系方式及认证记录。 */
    @Transactional(readOnly = true)
    public Author profile(long userId) {
        var record = mapper.profile(userId);
        if (record == null) {
            throw missing();
        }
        return new Author(
                record.getId(), record.getUsername(), record.getDisplayName(), record.getBio(), record.getAvatarFileId());
    }

    /** 分页读取启用账号仍公开的帖子，不暴露隐藏内容。 */
    @Transactional(readOnly = true)
    public PageResult<Post> posts(long userId, int page, int size) {
        PageResult.validate(page, size);
        profile(userId);
        var rows = postMapper.byAuthor(userId, true, size, (page - 1) * size);
        return new PageResult<>(posts.publicDetails(rows), page, size, postMapper.authorCount(userId, true));
    }

    /** 按发布时间分页读取未删除评论，点赞状态只属于已验证访问者。 */
    @Transactional(readOnly = true)
    public PageResult<Comment> comments(long postId, Long viewer, int page, int size) {
        PageResult.validate(page, size);
        requirePublic(postId, false);
        var items =
                mapper
                        .comments(postId, viewer == null ? -1L : viewer, size, (page - 1) * size)
                        .stream()
                        .map(this::comment)
                        .toList();
        return new PageResult<>(items, page, size, mapper.commentCount(postId));
    }

    /** 锁定公开帖子后保存评论，重复UUID必须保持正文和回复对象一致，已删除评论不能复活。 */
    public Comment write(long postId, WriteComment input, BusinessActor actor) {
        requirePublic(postId, true);
        if (input.body() == null
                || input.body().isBlank()
                || input.body().length() > 1000
                || input.requestId() == null) {
            throw bad("评论须为1至1000字的非空文字");
        }
        String body = input.body().trim();
        var prior = mapper.request(postId, actor.userId(), input.requestId().toString());
        if (prior != null) {
            if (prior.getDeleted()
                    || !prior.getBody().equals(body)
                    || !Objects.equals(prior.getReplyToCommentId(), input.replyToCommentId())) {
                throw conflict("评论请求已使用，请重新发布");
            }
            return read(prior.getId(), actor.userId());
        }
        if (input.replyToCommentId() != null
                && mapper.find(postId, input.replyToCommentId()) == null) {
            throw missing();
        }
        PostCommentRecord record = new PostCommentRecord();
        record.setPostId(postId);
        record.setAuthorUserId(actor.userId());
        record.setBody(body);
        record.setRequestId(input.requestId().toString());
        record.setReplyToCommentId(input.replyToCommentId());
        mapper.insert(record);
        if (rank != null) rank.changed(postId);
        return read(record.getId(), actor.userId());
    }

    /** 幂等设置或取消评论点赞，拒绝跨帖及已删除评论操作。 */
    public Comment like(long postId, long commentId, boolean enabled, BusinessActor actor) {
        requirePublic(postId, true);
        requireComment(postId, commentId);
        if (enabled) {
            mapper.likeComment(commentId, actor.userId());
        } else {
            mapper.unlikeComment(commentId, actor.userId());
        }
        return read(commentId, actor.userId());
    }

    /** 本人或管理员软删除评论，保留回复关系与请求标识。 */
    public void delete(long postId, long commentId, BusinessActor actor) {
        requirePublic(postId, true);
        var record = requireComment(postId, commentId);
        if (record.getAuthorUserId() != actor.userId() && !actor.roles().contains("ROLE_ADMIN")) {
            throw forbidden();
        }
        if (mapper.delete(commentId) == 1 && rank != null) rank.changed(postId);
    }

    /** 检查公开帖子，变更操作同时取得与隐藏操作相同的帖子锁。 */
    private void requirePublic(long postId, boolean lock) {
        listings.requirePost(postId);
        Long found;
        if (lock) {
            found = postMapper.lockPublic(postId);
        } else {
            found = postMapper.publicId(postId);
        }
        if (found == null) {
            throw missing();
        }
    }

    /** 读取同帖未删除评论，避免跨帖操作和已删除目标交互。 */
    private PostCommentRecord requireComment(long postId, long commentId) {
        var record = mapper.find(postId, commentId);
        if (record == null) {
            throw missing();
        }
        return record;
    }

    /** 返回已保存评论及当前访问者的点赞状态。 */
    private Comment read(long commentId, long viewer) {
        return comment(mapper.read(commentId, viewer));
    }

    /** 组装纯文本评论和最小作者资料，已删除回复目标不输出历史账号信息。 */
    private Comment comment(PostCommentRecord record) {
        Author author =
                new Author(
                        record.getAuthorUserId(),
                        record.getUsername(),
                        record.getDisplayName(),
                        record.getBio(), record.getAvatarFileId());
        return new Comment(
                record.getId(),
                author,
                record.getBody(),
                record.getCreatedAt(),
                record.getReplyToCommentId(),
                record.getReplyToUsername(),
                record.getLikeCount(),
                record.getLiked());
    }
}
