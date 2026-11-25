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

    /** 查询本人和目标用户的当前双向关注关系。 */
    @GetMapping("/api/users/{id}/follow")
    public ApiResponse<FollowState> relationship(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.relationship(id, BusinessActor.from(auth)));
    }

    /** 幂等关注目标用户，只有新建关系才产生通知。 */
    @PutMapping("/api/users/{id}/follow")
    public ApiResponse<FollowState> follow(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.follow(id, true, BusinessActor.from(auth)));
    }

    /** 取消当前关注关系，同时保留历史新增关注通知。 */
    @DeleteMapping("/api/users/{id}/follow")
    public ApiResponse<FollowState> unfollow(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.follow(id, false, BusinessActor.from(auth)));
    }
}
