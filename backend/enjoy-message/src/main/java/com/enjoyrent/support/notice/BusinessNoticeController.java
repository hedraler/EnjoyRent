package com.enjoyrent.support.notice;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.ChatScope;
import static com.enjoyrent.common.business.BusinessRules.forbidden;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 用户端业务通知接口。接收身份从登录账号取得，工作台提醒只在收件箱展示通用摘要。 */
@RestController
@RequestMapping("/api/me/business-notices")
@RequiredArgsConstructor
public class BusinessNoticeController {
    private final BusinessNoticeService inbox;

    /** 读取当前账号业务收件箱，可按未读状态分页。 */
    @GetMapping
    public ApiResponse<BusinessNoticeService.Inbox> list(Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size,
            @RequestParam(defaultValue="false") boolean onlyUnread,
            @RequestHeader(value=ChatScope.HEADER,defaultValue="PERSONAL") String workspace) {
        return ApiResponse.success(inbox.inbox(tenantInbox(auth,workspace), page, size, onlyUnread));
    }

    /** 读取属于当前租客的历史来信及关联业务的最新进度。 */
    @GetMapping("/{id}")
    public ApiResponse<tools.jackson.databind.JsonNode> detail(@PathVariable long id, Authentication auth,
            @RequestHeader(value=ChatScope.HEADER,defaultValue="PERSONAL") String workspace) {
        return ApiResponse.success(inbox.detail(id, tenantInbox(auth,workspace)));
    }

    private BusinessActor tenantInbox(Authentication auth,String workspace) {
        BusinessActor actor=BusinessActor.from(auth);
        ChatScope.workspace(workspace,actor);
        if (!"PERSONAL".equals(workspace) && !"TENANT".equals(workspace)) throw forbidden();
        return actor;
    }
}
