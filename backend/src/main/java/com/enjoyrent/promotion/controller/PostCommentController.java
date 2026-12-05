package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PostCommentContracts.*;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.service.PostCommentService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

/** 社区评论与公开作者HTTP入口，负责参数校验及认证身份提取。公开读取支持匿名，评论和点赞写入只使用认证账号。 */
@RestController
@RequiredArgsConstructor
public class PostCommentController {

    private final PostCommentService service;

    /** 公开读取帖子计数，登录时附带本人点赞和收藏状态。 */
    @GetMapping("/api/posts/{id}/social")
    public ApiResponse<Social> social(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.social(id, viewer(auth)));
    }

    /** 幂等点赞公开帖子。 */
    @PutMapping("/api/posts/{id}/like")
    public ApiResponse<Social> likePost(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.react(id, true, BusinessActor.from(auth)));
    }

    /** 幂等取消本人帖子点赞。 */
    @DeleteMapping("/api/posts/{id}/like")
    public ApiResponse<Social> unlikePost(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.react(id, false, BusinessActor.from(auth)));
    }

    /** 分页读取公开评论及可选本人点赞状态。 */
    @GetMapping("/api/posts/{id}/comments")
    public ApiResponse<PageResult<Comment>> comments(
            @PathVariable long id,
            Authentication auth,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.success(service.comments(id, viewer(auth), page, size));
    }

    /** 为当前账号发布评论或回复。 */
    @PostMapping("/api/posts/{id}/comments")
    public ApiResponse<Comment> write(
            @PathVariable long id, @Valid @RequestBody WriteComment body, Authentication auth) {
        return ApiResponse.success(service.write(id, body, BusinessActor.from(auth)));
    }

    /** 幂等点赞指定帖子的评论。 */
    @PutMapping("/api/posts/{id}/comments/{commentId}/like")
    public ApiResponse<Comment> like(
            @PathVariable long id, @PathVariable long commentId, Authentication auth) {
        return ApiResponse.success(service.like(id, commentId, true, BusinessActor.from(auth)));
    }

    /** 幂等取消本人评论点赞。 */
    @DeleteMapping("/api/posts/{id}/comments/{commentId}/like")
    public ApiResponse<Comment> unlike(
            @PathVariable long id, @PathVariable long commentId, Authentication auth) {
        return ApiResponse.success(service.like(id, commentId, false, BusinessActor.from(auth)));
    }

    /** 软删除本人评论或由管理员处理评论。 */
    @DeleteMapping("/api/posts/{id}/comments/{commentId}")
    public ApiResponse<Void> delete(
            @PathVariable long id, @PathVariable long commentId, Authentication auth) {
        service.delete(id, commentId, BusinessActor.from(auth));
        return ApiResponse.success();
    }

    /** 读取启用账号的公开资料。 */
    @GetMapping("/api/users/{id}/profile")
    public ApiResponse<Author> profile(@PathVariable long id) {
        return ApiResponse.success(service.profile(id));
    }

    /** 分页读取该用户仍公开的帖子。 */
    @GetMapping("/api/users/{id}/posts")
    public ApiResponse<PageResult<Post>> posts(
            @PathVariable long id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "12") int size) {
        return ApiResponse.success(service.posts(id, page, size));
    }

    /** 只从经过安全链验证的JWT读取可选访问者。 */
    private Long viewer(Authentication auth) {
        if (auth instanceof JwtAuthenticationToken) {
            return BusinessActor.from(auth).userId();
        }
        return null;
    }
}
