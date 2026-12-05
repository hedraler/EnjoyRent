package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorManagementContracts.*;
import com.enjoyrent.promotion.service.CreatorManagementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 创作者本人管理查询。身份只由认证令牌提供，查询参数不能指定其他账号。 */
@RestController @RequiredArgsConstructor
@RequestMapping("/api/creator")
public class CreatorManagementController {
    private final CreatorManagementService service;
    @GetMapping("/content")
    public ApiResponse<ContentPage> content(Authentication auth,
            @RequestParam(defaultValue="promotion") String kind, @RequestParam(defaultValue="all") String status,
            @RequestParam(defaultValue="") String keyword, @RequestParam(defaultValue="0") int days,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="8") int size) {
        return ApiResponse.success(service.content(BusinessActor.from(auth), kind, status, keyword, days, page, size));
    }
    @GetMapping("/cooperations")
    public ApiResponse<CooperationPage> cooperations(Authentication auth,
            @RequestParam(defaultValue="all") String status, @RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="8") int size) {
        return ApiResponse.success(service.cooperations(BusinessActor.from(auth), status, keyword, page, size));
    }
    @GetMapping("/units/{unitId}")
    public ApiResponse<PropertySummary> unit(Authentication auth, @PathVariable long unitId) {
        return ApiResponse.success(service.unit(BusinessActor.from(auth), unitId));
    }
    @GetMapping("/rewards")
    public ApiResponse<RewardPage> rewards(Authentication auth,
            @RequestParam(defaultValue="all") String kind, @RequestParam(defaultValue="all") String status,
            @RequestParam(defaultValue="") String keyword,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="8") int size) {
        return ApiResponse.success(service.rewards(BusinessActor.from(auth), kind, status, keyword, page, size));
    }
    @GetMapping("/rewards/{id}")
    public ApiResponse<ManagedReward> reward(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(service.reward(BusinessActor.from(auth), id));
    }
}
