package com.enjoyrent.support;

import com.enjoyrent.common.api.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.catalog.dto.CatalogContracts.View;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 用户端个人内容与未读查询入口。身份只从JWT取得，房源收藏仅返回当前仍公开的资料。 */
@RestController @RequiredArgsConstructor
public class UserHubController {
    private final PromotionService promotion;
    private final UserHubService service;
    /** 分页读取本人发布的帖子，普通发帖用户无需创作者身份。 */
    @GetMapping("/api/me/posts")
    public ApiResponse<PageResult<Post>> posts(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size){return ApiResponse.success(promotion.myPosts(BusinessActor.from(auth),page,size));}
    /** 读取本人仍公开的房源收藏，不会通过收藏重新公开下架房源。 */
    @GetMapping("/api/me/favorite-properties")
    public ApiResponse<PageResult<View>> properties(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size){return ApiResponse.success(service.favorites(BusinessActor.from(auth),page,size));}
    /** 将互动和业务通知与会话未读分别计数。 */
    @GetMapping("/api/me/unread-counts")
    public ApiResponse<UserHubService.Unread> unread(@RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth) {
        BusinessActor actor = BusinessActor.from(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success("CREATOR".equals(workspace) ? service.unread(actor,scope,"CREATOR") : service.unread(actor,scope));
    }
    /** 进入本人参与的对话后确认收到的咨询通知，不能替其他账号清理未读。 */
    @PostMapping("/api/me/conversations/{id}/read")
    public ApiResponse<Void> read(@PathVariable long id,
            @RequestBody(required=false) ReadThrough marker,
            @RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth) {
        BusinessActor actor = BusinessActor.from(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        if (marker==null || marker.throughMessageId()==null) service.readConversation(id,actor,scope);
        else service.readConversation(id,actor,scope,marker.throughMessageId());
        return ApiResponse.success();
    }
    public record ReadThrough(Long throughMessageId) {}
}
