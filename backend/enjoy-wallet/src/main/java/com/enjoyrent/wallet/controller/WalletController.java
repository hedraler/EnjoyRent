package com.enjoyrent.wallet.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.service.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 推广资金查询的HTTP入口，提供本人余额、流水、预留及演示能力查询，并为管理员提供只读核对接口。根据已认证身份确定账户归属，查询操作不修改余额。 */
@RestController @RequiredArgsConstructor
public class WalletController {
    private final WalletQueryService query;
    private final WalletSimulationPolicy simulation;

    /** 获取当前用户推广资金概览。 */
    @GetMapping("/api/wallet")
    public ApiResponse<Summary> summary(Authentication auth){return ApiResponse.success(query.summary(BusinessActor.from(auth)));}

    /** 即使演示入口关闭，也允许本人确认之前同一次充值是否已提交。 */
    @GetMapping("/api/wallet/top-ups/{requestId}")
    public ApiResponse<Transaction> topUp(@PathVariable java.util.UUID requestId,Authentication auth){return ApiResponse.success(query.topUp(requestId,BusinessActor.from(auth)));}

    /** 分页读取本人业务流水。 */
    @GetMapping("/api/wallet/transactions")
    public ApiResponse<PageResult<Transaction>> transactions(Authentication auth,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,
            @RequestParam(defaultValue="") String keyword){
        var actor=BusinessActor.from(auth);
        return ApiResponse.success(keyword.isEmpty()?query.transactions(actor,page,size):query.searchTransactions(actor,keyword,page,size));
    }

    /** 分页读取本人业务预留记录。 */
    @GetMapping("/api/wallet/reservations")
    public ApiResponse<PageResult<Reservation>> reservations(Authentication auth,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size){
        return ApiResponse.success(query.reservations(BusinessActor.from(auth),page,size));
    }

    /** 查询本次运行环境是否启用固定套餐演示充值。 */
    @GetMapping("/api/wallet/top-up-options")
    public ApiResponse<TopUpOptions> options(){return ApiResponse.success(simulation.options());}

    /** 管理员只读核对指定用户及全局账本，不提供自动修账动作。 */
    @GetMapping("/api/admin/wallet/reconciliation/{userId}")
    public ApiResponse<Reconciliation> reconcile(@PathVariable long userId,Authentication auth){return ApiResponse.success(query.reconcile(userId,BusinessActor.from(auth)));}

    /** 从核对页查看指定账户的原始流水及该账户分录。 */
    @GetMapping("/api/admin/wallet/{userId}/transactions")
    public ApiResponse<PageResult<Transaction>> auditTransactions(@PathVariable long userId,Authentication auth,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(query.auditTransactions(userId,BusinessActor.from(auth),page,size));
    }
}
