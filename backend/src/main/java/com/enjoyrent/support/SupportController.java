package com.enjoyrent.support;
import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 运营、咨询和站内通知的HTTP入口，负责参数绑定及真实身份传递。管理员操作由服务层检查资源权限和利益关系。 */
@RestController @RequiredArgsConstructor
public class SupportController {
    private final SupportService service;
    /** 读取本人展示资料。 */
    @GetMapping("/api/profile") public ApiResponse<Profile> profile(Authentication auth){return ApiResponse.success(service.profile(actor(auth)));}
    /** 更新本人资料，不接受角色或实名字段。 */
    @PutMapping("/api/profile") public ApiResponse<Profile> profile(@Valid @RequestBody ProfileUpdate body,Authentication auth){return ApiResponse.success(service.updateProfile(body,actor(auth)));}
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
    /** 收藏公开帖子。 */
    @PutMapping("/api/favorites/{id}") public ApiResponse<Void> favorite(@PathVariable long id,Authentication auth){service.favorite(id,true,actor(auth));return ApiResponse.success();}
    /** 取消本人收藏。 */
    @DeleteMapping("/api/favorites/{id}") public ApiResponse<Void> unfavorite(@PathVariable long id,Authentication auth){service.favorite(id,false,actor(auth));return ApiResponse.success();}
    /** 读取当前仍公开的收藏帖子。 */
    @GetMapping("/api/favorites") public ApiResponse<PageResult<Post>> favorites(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size){return ApiResponse.success(service.favorites(actor(auth),page,size));}
    /** 创建内容举报或业务运营申诉。 */
    @PostMapping("/api/support-cases") public ApiResponse<Case> report(@Valid @RequestBody Report body,Authentication auth){return ApiResponse.success(service.report(body,actor(auth)));}
    /** 本人查询申诉，管理员查询运营队列。 */
    @GetMapping("/api/support-cases") public ApiResponse<PageResult<Case>> cases(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size){return ApiResponse.success(service.cases(actor(auth),page,size));}
    /** 个人页固定为本人提交的工单，管理员进入用户端也不扩大范围。 */
    @GetMapping("/api/me/support-cases")
    public ApiResponse<PageResult<Case>> myCases(Authentication auth, @RequestParam(defaultValue="1") int page,
                                                  @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.myCases(actor(auth),page,size));
    }
    /** 从个人结案通知直达工单，编号不能代替提交人身份。 */
    @GetMapping("/api/me/support-cases/{id}")
    public ApiResponse<Case> myCase(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(service.myCase(id,actor(auth)));
    }
    /** 管理员留存独立核查结论。 */
    @PostMapping("/api/admin/support-cases/{id}/resolve") public ApiResponse<Void> resolve(@PathVariable long id,@Valid @RequestBody Resolve body,Authentication auth){service.resolve(id,body,actor(auth));return ApiResponse.success();}
    /** 管理员查询不可变关键操作记录。 */
    @GetMapping("/api/admin/operation-events") public ApiResponse<PageResult<Event>> events(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int size){return ApiResponse.success(service.events(actor(auth),page,size));}
    /** 本人及管理员查询独立预约款流水。 */
    @GetMapping("/api/deposit-transactions") public ApiResponse<PageResult<Deposit>> deposits(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size){return ApiResponse.success(service.deposits(actor(auth),page,size));}
    /** 个人预约款记录只包含本人作为房东或租客参与的预约。 */
    @GetMapping("/api/me/deposit-transactions")
    public ApiResponse<PageResult<Deposit>> myDeposits(Authentication auth, @RequestParam(defaultValue="1") int page,
                                                       @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.myDeposits(actor(auth),page,size));
    }
    /** 从安全链提取业务身份。 */
    private BusinessActor actor(Authentication auth){return BusinessActor.from(auth);}
}
