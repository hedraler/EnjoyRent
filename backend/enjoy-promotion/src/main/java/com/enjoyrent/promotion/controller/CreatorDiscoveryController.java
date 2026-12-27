package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorDiscoveryContracts.*;
import com.enjoyrent.promotion.service.CreatorDiscoveryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Deque;
import java.util.LinkedList;
import java.util.List;

/**
 * 创作者寻找尚未授权给本人的合作房源；身份仅从认证上下文读取。
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/creator/discovery")
public class CreatorDiscoveryController {
    private final CreatorDiscoveryService service;

    @GetMapping("/properties")
    public ApiResponse<PageResult<Property>> find(Authentication auth,
                                                  @RequestParam(defaultValue = "") String city, @RequestParam(defaultValue = "") String district,
                                                  @RequestParam(defaultValue = "") String mode, @RequestParam(required = false) Long minRentFen,
                                                  @RequestParam(required = false) Long maxRentFen, @RequestParam(defaultValue = "") String keyword,
                                                  @RequestParam(defaultValue = "false") boolean includePast, @RequestParam(defaultValue = "recommended") String sort,
                                                  @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "6") int size) {
        return ApiResponse.success(service.find(BusinessActor.from(auth), city, district, mode,
                minRentFen, maxRentFen, keyword, includePast, sort, page, size));

    }

    @GetMapping("/properties/{id}")
    public ApiResponse<Property> detail(Authentication auth, @PathVariable long id,
                                        @RequestParam(defaultValue = "false") boolean includePast) {
        return ApiResponse.success(service.detail(BusinessActor.from(auth), id, includePast));
    }

    @GetMapping("/regions")
    public ApiResponse<List<Region>> regions(Authentication auth, @RequestParam(defaultValue = "false") boolean includePast) {
        return ApiResponse.success(service.regions(BusinessActor.from(auth), includePast));
    }
}
