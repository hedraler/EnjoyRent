package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.promotion.dto.GeolocationContracts.Coordinates;
import com.enjoyrent.promotion.dto.GeolocationContracts.Region;
import com.enjoyrent.promotion.service.GeolocationService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 定位服务的匿名HTTP入口，负责绑定临时GPS请求并返回服务能力或行政区。请求不保存用户轨迹。 */
@RestController
@RequiredArgsConstructor
public class GeolocationController {

    private final GeolocationService service;

    /** 返回定位服务是否可用，不输出服务商凭据。 */
    @GetMapping("/api/discovery/location/status")
    public ApiResponse<Map<String, Boolean>> status() {
        return ApiResponse.success(Map.of("enabled", service.enabled()));
    }

    /** 按临时GPS坐标解析省市区，不更新账户地址。 */
    @PostMapping("/api/discovery/location")
    public ApiResponse<Region> locate(@Valid @RequestBody Coordinates input) {
        return ApiResponse.success(service.locate(input.latitude(), input.longitude()));
    }
}
