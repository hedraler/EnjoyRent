package com.enjoyrent.booking.controller;

import com.enjoyrent.booking.dto.BookingContracts.Booking;
import com.enjoyrent.booking.dto.BookingContracts.Reschedule;
import com.enjoyrent.booking.dto.BookingContracts.RescheduleDecision;
import com.enjoyrent.booking.service.BookingRescheduleService;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 接受前由租客直接修改，接受后由双方协商，不改变已有预约的履约和付款安排。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/bookings/{id}/reschedule")
public class BookingRescheduleController {
    private final BookingRescheduleService reschedules;

    /** 提交预约的新看房时间和事由，返回直接生效或等待对方确认的预约详情。 */
    @PostMapping
    public ApiResponse<Booking> request(@PathVariable long id, @Valid @RequestBody Reschedule body, Authentication auth) {
        return ApiResponse.success(reschedules.request(id, body, BusinessActor.from(auth)));
    }

    /** 对方确认或拒绝，提议人可以在确认前撤回。 */
    @PostMapping("/{decision:accept|reject|cancel}")
    public ApiResponse<Booking> decide(@PathVariable long id,@PathVariable String decision,
                                       @Valid @RequestBody RescheduleDecision body, Authentication auth) {
        return ApiResponse.success(reschedules.decide(id, decision, body.version(), BusinessActor.from(auth)));
    }
}
