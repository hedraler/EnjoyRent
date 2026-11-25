package com.enjoyrent.booking.controller;

import com.enjoyrent.booking.dto.BookingContracts;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 演示环境专用的预约付款入口，仅允许租客为本人的有效预约模拟支付固定50元。生产环境不注册该控制器，不能用请求参数冒充付款成功或改变金额。 */
@RestController @Profile("demo & !prod") @RequiredArgsConstructor
public class BookingDemoController {
    private final BookingService bookings;
    /** 在服务端状态和环境校验后完成模拟预约款支付。 */
    @PostMapping("/api/demo/bookings/{id}/pay")
    public ApiResponse<BookingContracts.Booking> pay(@PathVariable long id,Authentication auth){return ApiResponse.success(bookings.pay(id,BusinessActor.from(auth)));}
}
