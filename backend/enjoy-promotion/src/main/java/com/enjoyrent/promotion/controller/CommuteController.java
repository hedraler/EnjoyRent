package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.CommuteContracts.*;
import com.enjoyrent.promotion.service.CommuteService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/rent-assistant")
@RequiredArgsConstructor
public class CommuteController {
    private final CommuteService service;

    @PostMapping("/destinations/resolve")
    public ApiResponse<Places> resolve(@Valid @RequestBody Query query, Authentication authentication,
                                       HttpServletResponse response) {
        var actor=BusinessActor.from(authentication);
        actor.require("TENANT");
        response.setHeader("Cache-Control","no-store");
        return ApiResponse.success(service.resolve(query));
    }

    @PostMapping("/commutes/estimate")
    public ApiResponse<Estimates> estimate(@Valid @RequestBody Request query, Authentication authentication,
                                           HttpServletResponse response) {
        var actor=BusinessActor.from(authentication);
        actor.require("TENANT");
        response.setHeader("Cache-Control","no-store");
        return ApiResponse.success(service.estimate(query,actor.userId()));
    }
}
