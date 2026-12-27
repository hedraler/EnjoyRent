package com.enjoyrent.catalog.post;

import com.enjoyrent.catalog.post.PropertyPostContracts.*;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

/** 首页房源帖子互动入口。公开查询允许匿名，点赞、收藏及评论写入始终从JWT取得当前账号。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/properties/{id}")
public class PropertyPostController {
    private final PropertyPostService service;

    /** 读取公开房东展示资料、计数和可选的本人互动状态。 */
    @GetMapping("/social")
    public ApiResponse<Social> social(@PathVariable long id, Authentication auth) {
        Long viewer = auth instanceof JwtAuthenticationToken ? BusinessActor.from(auth).userId() : null;
        return ApiResponse.success(service.social(id, viewer));
    }

    /** 匿名分页读取当前仍公开的房源评论。 */
    @GetMapping("/comments")
    public ApiResponse<PageResult<Comment>> comments(@PathVariable long id,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int size,Authentication auth) {
        Long viewer=auth instanceof JwtAuthenticationToken?BusinessActor.from(auth).userId():null;
        return ApiResponse.success(service.comments(id, page, size,viewer));
    }

    /** 幂等点赞当前房源帖子。 */
    @PutMapping("/like")
    public ApiResponse<Social> like(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.react(id, false, true, BusinessActor.from(auth)));
    }

    /** 幂等取消当前账号点赞。 */
    @DeleteMapping("/like")
    public ApiResponse<Social> unlike(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.react(id, false, false, BusinessActor.from(auth)));
    }

    /** 幂等收藏当前房源帖子。 */
    @PutMapping("/favorite")
    public ApiResponse<Social> favorite(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.react(id, true, true, BusinessActor.from(auth)));
    }

    /** 幂等取消当前账号收藏。 */
    @DeleteMapping("/favorite")
    public ApiResponse<Social> unfavorite(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.react(id, true, false, BusinessActor.from(auth)));
    }

    /** 发布评论并返回持久化结果；作者由认证身份决定。 */
    @PostMapping("/comments")
    public ApiResponse<Comment> comment(@PathVariable long id, @Valid @RequestBody WriteComment body, Authentication auth) {
        return ApiResponse.success(service.addComment(id, body, BusinessActor.from(auth)));
    }

    /** 删除本人评论或由管理员处理公开评论。 */
    @DeleteMapping("/comments/{commentId}")
    public ApiResponse<Void> deleteComment(@PathVariable long id, @PathVariable long commentId, Authentication auth) {
        service.deleteComment(id, commentId, BusinessActor.from(auth));
        return ApiResponse.success();
    }

    /** 幂等点赞同一房源下的未删除评论。 */
    @PutMapping("/comments/{commentId}/like")
    public ApiResponse<Comment> likeComment(@PathVariable long id,@PathVariable long commentId,Authentication auth){return ApiResponse.success(service.likeComment(id,commentId,true,BusinessActor.from(auth)));}

    /** 幂等取消当前账号对房源评论的点赞。 */
    @DeleteMapping("/comments/{commentId}/like")
    public ApiResponse<Comment> unlikeComment(@PathVariable long id,@PathVariable long commentId,Authentication auth){return ApiResponse.success(service.likeComment(id,commentId,false,BusinessActor.from(auth)));}
}
