package com.enjoyrent.support.share;

import com.enjoyrent.common.api.*;
import com.enjoyrent.support.ChatScope;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.share.PostShareContracts.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 本人最近聊天收件人与帖子分享入口，所有写入均取服务端认证用户。 */
@RestController @RequiredArgsConstructor
public class PostShareController {
    private final PostShareService service;
    /** 分页查询本人最近实际聊天用户，按会话分页，快捷浮层取前11项。 */
    @GetMapping("/api/me/share-recipients")
    public ApiResponse<PageResult<Recipient>> recipients(@RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth,
            @RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="11") int size) {
        BusinessActor actor = BusinessActor.from(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success(service.recipients(actor,q,page,size,scope));
    }
    /** 原子分享给一人或多人，返回可供重试核对的独立消息ID。 */
    @PostMapping("/api/posts/{id}/shares")
    public ApiResponse<Result> share(@PathVariable long id,@Valid @RequestBody Share input,
            @RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth) {
        BusinessActor actor = BusinessActor.from(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success(service.share(id,input,actor,scope));
    }
}
