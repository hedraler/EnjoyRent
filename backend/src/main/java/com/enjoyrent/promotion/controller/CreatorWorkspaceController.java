package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorWorkspaceContracts.Overview;
import com.enjoyrent.promotion.service.CreatorWorkspaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 创作者独立工作台的只读入口，沿用creator前缀角色准入与服务端身份。 */
@RestController
@RequiredArgsConstructor
public class CreatorWorkspaceController {
    private final CreatorWorkspaceService service;

    /** 获取本人内容统计、授权提醒、净收益及最近发布分页。 */
    @GetMapping("/api/creator/overview")
    public ApiResponse<Overview> overview(
            Authentication auth,
            @RequestParam(defaultValue = "all") String kind,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "5") int size) {
        return ApiResponse.success(service.overview(BusinessActor.from(auth), kind, page, size));
    }
}
