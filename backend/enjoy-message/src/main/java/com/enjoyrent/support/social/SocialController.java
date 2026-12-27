package com.enjoyrent.support.social;

import com.enjoyrent.common.api.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.social.SocialContracts.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 互动收件箱和用户关注的认证入口。访问者和通知接收人均取自JWT，客户端不能替别人关注或读取他人的收件箱。 */
@RestController
@RequiredArgsConstructor
public class SocialController {
    private final SocialService service;

    /** 分页读取本人指定类别的互动通知。 */
    @GetMapping("/api/activity-notifications")
    public ApiResponse<PageResult<Activity>> activities(@RequestParam(defaultValue="comments") String category,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int size, Authentication auth) {
        return ApiResponse.success(service.activities(category, BusinessActor.from(auth), page, size));
    }

    /** 只标记本人的互动通知已读。 */
    @PostMapping("/api/activity-notifications/{id}/read")
    public ApiResponse<Void> read(@PathVariable long id, Authentication auth) {
        service.read(id, BusinessActor.from(auth));
        return ApiResponse.success();
    }

}
