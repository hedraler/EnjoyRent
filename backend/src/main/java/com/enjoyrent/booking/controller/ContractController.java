package com.enjoyrent.booking.controller;

import com.enjoyrent.booking.dto.BookingContracts.Action;
import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.booking.service.ContractService;
import com.enjoyrent.common.api.*;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 线上合同HTTP入口，允许房东邀请、租客签署和双方查看合同及账单，身份只来自认证令牌。 */
@RestController @RequiredArgsConstructor
public class ContractController {
    private final ContractService contracts;
    /** 房东从有效到场预约发出模板合同。 */
    @PostMapping("/api/bookings/{id}/contracts") public ApiResponse<Contract> invite(@PathVariable long id,@Valid @RequestBody Invite body,Authentication auth){return ApiResponse.success(contracts.invite(id,body,BusinessActor.from(auth)));}
    /** 分页读取本人合同，管理员可查看全队列。 */
    @GetMapping("/api/contracts") public ApiResponse<PageResult<Contract>> list(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,@RequestParam(defaultValue="") String perspective){return ApiResponse.success(perspective.isEmpty()?contracts.list(BusinessActor.from(auth),page,size):contracts.personalList(BusinessActor.from(auth),perspective,page,size));}
    /** 查看固定合同内容、签署记录和自动生成的各期租金账单。 */
    @GetMapping("/api/contracts/{id}") public ApiResponse<Contract> detail(@PathVariable long id,Authentication auth){return ApiResponse.success(contracts.detail(id,BusinessActor.from(auth)));}
    /** 从一张账单定位当前租客的合同，包含该合同全部期间和最新付款记录。 */
    @GetMapping("/api/me/rent-bills/{id}/contract")
    public ApiResponse<Contract> tenantBill(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(contracts.tenantBill(id, BusinessActor.from(auth)));
    }
    /** 当前租客签署已查看的固定合同内容。 */
    @PostMapping("/api/contracts/{id}/sign") public ApiResponse<Contract> sign(@PathVariable long id,@Valid @RequestBody Sign body,Authentication auth){return ApiResponse.success(contracts.sign(id,body,BusinessActor.from(auth)));}
    /** 参与者取消尚未首付生效的合同。 */
    @PostMapping("/api/contracts/{id}/cancel") public ApiResponse<Contract> cancel(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(contracts.cancel(id,body,BusinessActor.from(auth)));}
}
