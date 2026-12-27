package com.enjoyrent.wallet.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.service.WalletDemoService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 演示充值HTTP入口，仅在明确启用demo且未启用prod时注册。请求只指定套餐与幂等UUID，后端决定金额并限制为当前房东本人账户。 */
@RestController @RequiredArgsConstructor @Profile("demo & !prod")
public class WalletDemoController {
    private final WalletDemoService service;
    private final com.enjoyrent.wallet.service.MemberStatus members;

    /** 执行或确认同一次模拟充值，成功及幂等重试均返回原业务流水。 */
    @PostMapping("/api/demo/wallet/top-ups")
    public ApiResponse<Transaction> topUp(@Valid @RequestBody TopUp body,Authentication auth){
        var actor=BusinessActor.from(auth);
        actor.require("OWNER");
        members.requireEnabled(actor.userId());
        return ApiResponse.success(service.topUp(body,actor));
    }
}
