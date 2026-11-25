package com.enjoyrent.promotion;

import com.enjoyrent.common.api.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

/** 定位服务的匿名入口，坐标放在请求体中且不持久化。客户端先查询能力，再通过浏览器权限申请定位。 */
@RestController @RequiredArgsConstructor
public class GeolocationController {
    private final GeolocationService service;
    /** 返回定位服务可用性，不返回服务商凭据。 */
    @GetMapping("/api/discovery/location/status")
    public ApiResponse<Map<String,Boolean>> status(){return ApiResponse.success(Map.of("enabled",service.enabled()));}
    /** 浏览器提交GPS经纬度，服务端限制范围及外部服务超时。 */
    public record Coordinates(@NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,@NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude){}
    /** 按请求临时解析行政区，不记录用户轨迹或更新其账户地址。 */
    @PostMapping("/api/discovery/location")
    public ApiResponse<GeolocationService.Region> locate(@Valid @RequestBody Coordinates input){return ApiResponse.success(service.locate(input.latitude(),input.longitude()));}
}
