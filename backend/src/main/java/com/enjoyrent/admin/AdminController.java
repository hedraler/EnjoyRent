package com.enjoyrent.admin;

import com.enjoyrent.admin.AdminOperations.*;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 管理端运营工作台。安全链与服务层均要求 ADMIN。 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminController {
    private final AdminOperations operations;

    /** 读取当前管理工作台的待办数量与平台业务统计。 */
    @GetMapping("/overview")
    public ApiResponse<Overview> overview(Authentication auth) {
        return ApiResponse.success(operations.overview(BusinessActor.from(auth)));
    }

    /** 按角色、启用状态和账号编号分页查询用户。 */
    @GetMapping("/accounts")
    public ApiResponse<PageResult<Account>> accounts(Authentication auth,
            @RequestParam(defaultValue = "") String role, @RequestParam(required = false) Boolean enabled,
            @RequestParam(required = false) Long id, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "15") int size) {
        return ApiResponse.success(operations.accounts(BusinessActor.from(auth), role, enabled, id, page, size));
    }

    /** 提交账号启停决定，沿用操作人身份和页面读取的审计版本。 */
    @PutMapping("/accounts/{id}/status")
    public ApiResponse<Account> decide(Authentication auth, @PathVariable long id,
                                       @Valid @RequestBody AccountDecision request) {
        return ApiResponse.success(operations.decide(BusinessActor.from(auth), id, request));
    }

    /** 按可见状态、帖子编号或合作编号查询待核对的社区内容。 */
    @GetMapping("/posts")
    public ApiResponse<PageResult<ModeratedPost>> posts(Authentication auth,
            @RequestParam(defaultValue = "") String status, @RequestParam(required = false) Long id,
            @RequestParam(required = false) Long cooperationId, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ApiResponse.success(operations.posts(BusinessActor.from(auth), status, id, cooperationId, page, size));
    }

    /** 按合作状态、编号或参与账号查询房东与创作者的推广关系。 */
    @GetMapping("/cooperations")
    public ApiResponse<PageResult<Partnership>> cooperations(Authentication auth,
            @RequestParam(defaultValue = "") String status, @RequestParam(required = false) Long id,
            @RequestParam(required = false) Long userId, @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "15") int size) {
        return ApiResponse.success(operations.partnerships(BusinessActor.from(auth), status, id, userId, page, size));
    }
}
