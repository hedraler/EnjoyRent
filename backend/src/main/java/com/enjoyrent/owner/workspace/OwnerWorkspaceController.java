package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.booking.dto.BookingContracts.Reward;
import com.enjoyrent.booking.dto.BookingContracts.Booking;
import com.enjoyrent.booking.dto.BookingContracts.Intent;
import com.enjoyrent.booking.dto.ContractContracts.Contract;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.ContractService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.notice.BusinessNoticeService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 提供当前房东的工作台读接口。业务决定继续通过预约、合作等领域的版本化写接口提交。 */
@RestController
@RequestMapping("/api/owner/workspace")
@RequiredArgsConstructor
public class OwnerWorkspaceController {
    private final OwnerWorkspaceService workspace;
    private final BusinessNoticeService notices;
    private final RewardService rewards;
    private final BookingService bookings;
    private final LeaseService leases;
    private final ContractService contracts;

    /** 返回首页及上海时间今天或明天的接待日程。 */
    @GetMapping("/overview")
    public ApiResponse<OwnerWorkspaceService.Overview> overview(Authentication auth, @RequestParam(defaultValue="0") int day,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="3") int size) {
        return ApiResponse.success(workspace.overview(BusinessActor.from(auth), day, page, size));
    }

    /** 分页读取尚待房东确认的预约。 */
    @GetMapping("/requests")
    public ApiResponse<PageResult<OwnerWorkspaceService.Visit>> requests(Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="8") int size) {
        return ApiResponse.success(workspace.requests(BusinessActor.from(auth), page, size));
    }

    /** 定位本人接待的一笔预约。 */
    @GetMapping("/visits/{id}")
    public ApiResponse<OwnerWorkspaceService.Visit> visit(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(workspace.visit(BusinessActor.from(auth), id));
    }

    /** 分页读取当前房东收到的创作者报价。 */
    @GetMapping("/offers")
    public ApiResponse<PageResult<OwnerWorkspaceService.Offer>> offers(Authentication auth, @RequestParam(defaultValue="all") String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="8") int size) {
        return ApiResponse.success(workspace.offers(BusinessActor.from(auth), status, page, size));
    }

    /** 定位合作报价及其费用明细。 */
    @GetMapping("/offers/{id}")
    public ApiResponse<OwnerWorkspaceService.Offer> offer(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(workspace.offer(BusinessActor.from(auth), id));
    }

    /** 打开可办理到场核验等下一步操作的完整预约记录。 */
    @GetMapping("/bookings/{id}")
    public ApiResponse<Booking> booking(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(bookings.ownerDetail(id, BusinessActor.from(auth)));
    }

    /** 通过通知打开具体的成交意向及房东本人凭证。 */
    @GetMapping("/intents/{id}")
    public ApiResponse<Intent> intent(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(leases.ownerDetail(id, BusinessActor.from(auth)));
    }

    /** 读取本人出租合同与账单，供房东工作台按期次定位。 */
    @GetMapping("/contracts/{id}")
    public ApiResponse<Contract> contract(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(contracts.ownerDetail(id, BusinessActor.from(auth)));
    }

    /** 定位房东通知中具体的一笔到场或成交奖励。 */
    @GetMapping("/rewards/{id}")
    public ApiResponse<Reward> reward(Authentication auth, @PathVariable long id) {
        return ApiResponse.success(rewards.ownerDetail(id, BusinessActor.from(auth)));
    }

    /** 按业务中的房东参与关系读取通知，附同一范围的未读总数。 */
    @GetMapping("/notices")
    public ApiResponse<BusinessNoticeService.OwnerInbox> notices(Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="8") int size) {
        return ApiResponse.success(notices.ownerInbox(BusinessActor.from(auth), page, size));
    }
}
