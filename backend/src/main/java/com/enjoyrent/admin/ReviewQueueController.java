package com.enjoyrent.admin;

import com.enjoyrent.booking.dto.BookingContracts.Booking;
import com.enjoyrent.booking.dto.BookingContracts.Intent;
import com.enjoyrent.booking.dto.BookingContracts.Reward;
import com.enjoyrent.booking.dto.ContractContracts.Contract;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.ContractService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.SupportContracts.Case;
import com.enjoyrent.support.SupportService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 概览中的每项待办都能按状态定位到完整分页，管理员审核沿用领域服务的写入和回避规则。 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class ReviewQueueController {
    private final BookingService bookings;
    private final LeaseService leases;
    private final RewardService rewards;
    private final ContractService contracts;
    private final SupportService support;

    /** 分页查询预约核查队列，并标记当前管理员需回避的预约。 */
    @GetMapping("/bookings")
    public ApiResponse<PageResult<Booking>> bookings(Authentication auth, @RequestParam(required=false) Long id,
            @RequestParam(defaultValue="") String status, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(bookings.reviewQueue(BusinessActor.from(auth), id, status, page, size));
    }

    /** 查询成交意向，支持将待审核和争议记录合并为一个待办队列。 */
    @GetMapping("/intents")
    public ApiResponse<PageResult<Intent>> intents(Authentication auth, @RequestParam(required=false) Long id,
            @RequestParam(defaultValue="") String status, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(leases.reviewQueue(BusinessActor.from(auth), id, status, page, size));
    }

    /** 按奖励编号与状态查询结算、异议和冲正情况。 */
    @GetMapping("/rewards")
    public ApiResponse<PageResult<Reward>> rewards(Authentication auth, @RequestParam(required=false) Long id,
            @RequestParam(defaultValue="") String status, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(rewards.reviewQueue(BusinessActor.from(auth), id, status, page, size));
    }

    /** 读取供管理端核对的租赁合同与账单，不代替双方签署或付款。 */
    @GetMapping("/contracts")
    public ApiResponse<PageResult<Contract>> contracts(Authentication auth, @RequestParam(required=false) Long id,
            @RequestParam(defaultValue="") String status, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(contracts.reviewQueue(BusinessActor.from(auth), id, status, page, size));
    }

    /** 按工单编号及结案状态查询举报与申诉，附当前审核人的回避标记。 */
    @GetMapping("/support-cases")
    public ApiResponse<PageResult<Case>> cases(Authentication auth, @RequestParam(required=false) Long id,
            @RequestParam(defaultValue="") String status, @RequestParam(defaultValue="1") int page,
            @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(support.reviewQueue(BusinessActor.from(auth), id, status, page, size));
    }
}
