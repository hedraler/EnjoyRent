package com.enjoyrent.support;
import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 运营、咨询和站内通知的HTTP入口，负责参数绑定及真实身份传递。管理员操作由服务层检查资源权限和利益关系。 */
@RestController @RequiredArgsConstructor
public class SupportController {
    private final SupportService service;
    /** 分页查询本人通知。 */
    @GetMapping("/api/notifications")
    public ApiResponse<PageResult<Notice>> notices(@RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth,
            @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="10") int size) {
        BusinessActor actor = actor(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success("CREATOR".equals(workspace) ? service.notices(actor,page,size,scope,"CREATOR") : service.notices(actor,page,size,scope));
    }
    /** 标记本人通知已读。 */
    @PostMapping("/api/notifications/{id}/read")
    public ApiResponse<Void> read(@PathVariable long id,
            @RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth) {
        BusinessActor actor = actor(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        if ("CREATOR".equals(workspace)) service.read(id,actor,scope,"CREATOR");
        else service.read(id,actor,scope);
        return ApiResponse.success();
    }
    /** 从公开内容建立文字咨询。 */
    @PostMapping("/api/conversations")
    public ApiResponse<Conversation> contact(@Valid @RequestBody Contact body,
            @RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth) {
        BusinessActor actor = actor(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success(service.contact(body,actor,scope));
    }
    /** 查询本人会话。 */
    @GetMapping("/api/conversations")
    public ApiResponse<PageResult<Conversation>> conversations(@RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth,
            @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="10") int size) {
        BusinessActor actor = actor(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success(service.conversations(actor,page,size,scope));
    }
    /** 按ID读取本人参与的会话摘要。 */
    @GetMapping("/api/conversations/{id}")
    public ApiResponse<Conversation> conversation(@PathVariable long id,
            @RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth) {
        BusinessActor actor = actor(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success(service.conversationDetail(id,actor,scope));
    }
    /** 查询本人参与会话中的消息。 */
    @GetMapping("/api/conversations/{id}/messages")
    public ApiResponse<PageResult<Message>> messages(@PathVariable long id,
            @RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth,
            @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="20") int size) {
        BusinessActor actor = actor(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        return ApiResponse.success(service.messages(id,actor,page,size,scope));
    }
    /** 幂等发送纯文字咨询。 */
    @PostMapping("/api/conversations/{id}/messages")
    public ApiResponse<Void> send(@PathVariable long id,@Valid @RequestBody Send body,
            @RequestHeader(value=ChatScope.HEADER, defaultValue="PERSONAL") String workspace, Authentication auth) {
        BusinessActor actor = actor(auth);
        ChatScope scope = ChatScope.workspace(workspace, actor);
        service.send(id,body,actor,scope);
        return ApiResponse.success();
    }
    private BusinessActor actor(Authentication auth){return BusinessActor.from(auth);}
}
