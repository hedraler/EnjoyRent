package com.enjoyrent.booking.controller;

import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.booking.service.RentService;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 演示环境的租金支付入口，仅租客本人可主动支付自己的账单，生产环境不注册。 */
@RestController @Profile("demo & !prod") @RequiredArgsConstructor
public class RentDemoController {
    private final RentService rents;
    /** 模拟支付指定账单，服务端决定金额并原子完成首期抵扣及成交确认。 */
    @PostMapping("/api/demo/rent-bills/{id}/pay") public ApiResponse<Contract> pay(@PathVariable long id,@Valid @RequestBody Pay body,Authentication auth){return ApiResponse.success(rents.pay(id,body,BusinessActor.from(auth)));}
}
