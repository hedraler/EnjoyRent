package com.enjoyrent.owner.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.owner.dto.OwnerContracts.*;
import com.enjoyrent.owner.service.OwnerApplicationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 房东认证的HTTP入口，提供本人申请和管理员审核接口。将已认证身份交给服务层，并返回本人申请或审核结果。 */
@RestController @RequiredArgsConstructor
public class OwnerApplicationController {
    private final OwnerApplicationService service;

    /** 创建本人认证申请，成功返回201。 */
    @PostMapping("/api/owner-applications")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<View> submit(@Valid @RequestBody Submit body, Authentication authentication) {
        return ApiResponse.success(service.submit(body, BusinessActor.from(authentication)));
    }

    /** 分页查询本人提交的申请及审核历史。 */
    @GetMapping("/api/owner-applications")
    public ApiResponse<PageResult<View>> mine(Authentication authentication,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.mine(BusinessActor.from(authentication), page, size));
    }

    /** 管理员分页查询指定状态的认证申请。 */
    @GetMapping("/api/admin/owner-applications")
    public ApiResponse<PageResult<View>> queue(Authentication authentication,
            @RequestParam(defaultValue="PENDING") String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.queue(BusinessActor.from(authentication), status, page, size));
    }

    /** 管理员提交审核决定，通过时将OWNER角色与稳定身份一起保存。 */
    @PostMapping("/api/admin/owner-applications/{id}/review")
    public ApiResponse<View> review(@PathVariable long id, @Valid @RequestBody Review body, Authentication authentication) {
        return ApiResponse.success(service.review(id, body, BusinessActor.from(authentication)));
    }
}
