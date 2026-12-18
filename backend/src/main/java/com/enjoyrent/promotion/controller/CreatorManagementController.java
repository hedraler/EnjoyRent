package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorManagementContracts.*;
import com.enjoyrent.promotion.service.CreatorManagementService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 创作者本人管理查询。身份只由认证令牌提供，查询参数不能指定其他账号。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/creator")
public class CreatorManagementController {
    private final CreatorManagementService service;

    /** 查询当前创作者本人发布的内容与互动统计。 */
    @GetMapping("/content")
    public ApiResponse<ContentPage> content(Authentication auth,
            @RequestParam(defaultValue = "promotion") String kind, @RequestParam(defaultValue = "all") String status,
            @RequestParam(defaultValue = "") String keyword, @RequestParam(defaultValue = "0") int days,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "8") int size) {
        return ApiResponse.success(service.content(BusinessActor.from(auth), kind, status, keyword, days, page, size));
    }

    /** 读取本人合作列表和有效期统计。 */
    @GetMapping("/cooperations")
    public ApiResponse<CooperationPage> cooperations(Authentication auth,
            @RequestParam(defaultValue = "all") String status, @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "8") int size) {
        return ApiResponse.success(service.cooperations(BusinessActor.from(auth), status, keyword, page, size));
    }

    /** 返回指定出租对象的公开摘要，供创作者编辑推广帖时复核。 */
    @GetMapping("/units/{unitId}")
    public ApiResponse<PropertySummary> unit(Authentication auth, @PathVariable long unitId) {
        return ApiResponse.success(service.unit(BusinessActor.from(auth), unitId));
    }

    /** 解析按出租对象进入的合作链接，已有本人报价时返回对应详情。 */
    @GetMapping("/units/{unitId}/entry")
    public ApiResponse<UnitEntry> entry(Authentication auth, @PathVariable long unitId) {
        return ApiResponse.success(service.entry(BusinessActor.from(auth), unitId));
    }

    /** 按当前创作者身份查询收益明细与净收益汇总。 */
    @GetMapping("/rewards")
    public ApiResponse<RewardPage> rewards(Authentication auth,
            @RequestParam(defaultValue = "all") String kind, @RequestParam(defaultValue = "all") String status,
            @RequestParam(defaultValue = "") String keyword,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "8") int size) {
        return ApiResponse.success(service.rewards(BusinessActor.from(auth), kind, status, keyword, page, size));
    }

    /** 只允许创作者查看归属于本人账号的奖励。 */
    @GetMapping("/rewards/{id}")
    public ApiResponse<ManagedReward> reward(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(service.reward(BusinessActor.from(auth), id));
    }
}
