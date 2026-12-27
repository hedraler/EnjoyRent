package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CreatorApplicationContracts.*;
import com.enjoyrent.promotion.service.CreatorApplicationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class CreatorApplicationController {
    private final CreatorApplicationService applications;

    @GetMapping("/api/me/creator-enrollment")
    public ApiResponse<Application> mine(Authentication auth) {
        return ApiResponse.success(applications.mine(BusinessActor.from(auth)));
    }

    @GetMapping("/api/me/creator-enrollment/posts")
    public ApiResponse<PageResult<SamplePost>> samples(@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size, Authentication auth) {
        return ApiResponse.success(applications.samples(BusinessActor.from(auth), q, page, size));
    }

    @PostMapping("/api/me/creator-enrollment")
    public ApiResponse<Application> submit(@Valid @RequestBody Submit input, Authentication auth) {
        return ApiResponse.success(applications.submit(input, BusinessActor.from(auth)));
    }

    @GetMapping("/api/admin/creator-applications")
    public ApiResponse<PageResult<Application>> queue(@RequestParam(defaultValue="PENDING") String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size, Authentication auth) {
        return ApiResponse.success(applications.queue(status, page, size, BusinessActor.from(auth)));
    }

    @GetMapping("/api/admin/creator-applications/{id}")
    public ApiResponse<Application> detail(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(applications.detail(id, BusinessActor.from(auth)));
    }

    @PostMapping("/api/admin/creator-applications/{id}/review")
    public ApiResponse<Application> review(@PathVariable long id, @Valid @RequestBody Review input, Authentication auth) {
        return ApiResponse.success(applications.review(id, input, BusinessActor.from(auth)));
    }
}
