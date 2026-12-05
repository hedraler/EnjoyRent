package com.enjoyrent.catalog.controller;

import com.enjoyrent.catalog.cache.PropertyCreatedDelivery;
import com.enjoyrent.common.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.cache.property-events.enabled", havingValue = "true")
public class PropertyOutboxAdminController {
    private final PropertyCreatedDelivery delivery;

    @PostMapping("/api/admin/property-outbox/{propertyId}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Void> replay(@PathVariable long propertyId) {
        if (propertyId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "房源 ID 无效");
        try {
            if (!delivery.replay(propertyId)) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "投递暂不可用");
        } catch (EmptyResultDataAccessException absent) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有该房源的创建事件");
        }
        return ApiResponse.success(null);
    }
}
