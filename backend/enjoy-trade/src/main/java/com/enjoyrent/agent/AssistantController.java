package com.enjoyrent.agent;

import com.enjoyrent.booking.service.AssistantBookingService;
import com.enjoyrent.booking.service.AssistantBookingService.*;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** 享租客找房助手的登录态接口。主体只取自现有认证链，所有金额单位均为分。 */
@RestController
@RequestMapping("/api/rent-assistant")
@RequiredArgsConstructor
public class AssistantController {
    private final AssistantCatalog catalog;
    private final AssistantBookingService bookings;

    /** 读取本人可租的已审核库存，不产生浏览和触达。 */
    @GetMapping("/inventory")
    public ApiResponse<AssistantCatalog.Inventory> inventory(@RequestParam(defaultValue = "0") long after,
                                                            Authentication auth) {
        return ApiResponse.success(catalog.inventory(after, BusinessActor.from(auth)));
    }

    /** 独立索引任务使用管理授权。普通对话的用户委托不能取得整库快照。 */
    @GetMapping("/public-index")
    public ApiResponse<AssistantCatalog.IndexPage> snapshot(@RequestParam(defaultValue = "0") long after,
                                                           Authentication auth) {
        return ApiResponse.success(catalog.snapshot(after,BusinessActor.from(auth)));
    }

    /** 在展示、跳转、对比或约看前按稳定的房间编号复查。 */
    @PostMapping("/units/check")
    public ApiResponse<List<AssistantCatalog.Check>> check(@RequestBody List<Long> ids, Authentication auth) {
        return ApiResponse.success(catalog.check(ids, BusinessActor.from(auth)));
    }

    /** 取得按服务器时钟计算的可申请日期范围。 */
    @GetMapping("/window")
    public ApiResponse<Window> window() {
        return ApiResponse.success(bookings.window());
    }

    /** 只读预览，核对版本、金额、时间及当前租客是否有重复预约。 */
    @PostMapping("/preview")
    public ApiResponse<Window> preview(@Valid @RequestBody Selection selection, Authentication auth) {
        return ApiResponse.success(bookings.preview(selection, BusinessActor.from(auth)));
    }

    /** 按本人明确确认的原请求提交，复用已有预约事务。 */
    @PostMapping("/bookings")
    public ApiResponse<Receipt> confirm(@Valid @RequestBody Confirmation input, Authentication auth) {
        return ApiResponse.success(bookings.confirm(input, BusinessActor.from(auth)));
    }

    /** 只查询当前租客，响应丢失时使用原请求号恢复。 */
    @GetMapping("/bookings/{requestId}")
    public ApiResponse<Receipt> lookup(@PathVariable UUID requestId, Authentication auth) {
        return ApiResponse.success(bookings.lookup(requestId, BusinessActor.from(auth)));
    }
}
