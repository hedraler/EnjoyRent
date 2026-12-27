package com.enjoyrent.booking.controller;

import com.enjoyrent.infrastructure.worker.WorkerOnly;

import com.enjoyrent.infrastructure.messaging.BookingDelivery;
import com.enjoyrent.common.api.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 预约消息运维入口，由现有管理员安全链鉴权，按原事件标识恢复一项待发任务。 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.booking.mq-enabled", havingValue = "true")
@WorkerOnly
public class BookingOutboxAdminController {
    private final BookingDelivery delivery;

    /** 接受一次定点恢复请求，返回已入队；发送确认及消费结果可按同一 Key 查证。 */
    @PostMapping("/api/admin/booking-outbox/{eventId}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Void> retry(@PathVariable String eventId) {
        try {
            if (!delivery.replay(eventId)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "投递队列暂满");
            }
            return ApiResponse.success();
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "预约事件标识无效");
        } catch (EmptyResultDataAccessException missing) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "预约消息任务不存在");
        }
    }
}
