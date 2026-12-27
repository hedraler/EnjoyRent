package com.enjoyrent.booking.controller;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 预约、成交与奖励HTTP入口，负责校验请求并传入真实登录身份。所有状态、归属、金额及审查权限由业务服务检查。 */
@RestController @RequiredArgsConstructor
public class BookingController {
    private final BookingService bookings;
    private final LeaseService leases;
    private final RewardService rewards;
    /** 匿名读取当前公开房源的分间出租状态。 */
    @GetMapping("/api/properties/{id}/availability") public ApiResponse<java.util.List<Availability>> availability(@PathVariable long id){return ApiResponse.success(bookings.availability(id));}
    /** 租客创建固定来源预约。 */
    @PostMapping("/api/bookings") public ApiResponse<Booking> create(@Valid @RequestBody Create body,Authentication auth){return ApiResponse.success(bookings.create(body,actor(auth)));}
    /** 分页读取本人预约及推荐记录。 */
    @GetMapping("/api/bookings") public ApiResponse<PageResult<Booking>> list(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,@RequestParam(defaultValue="") String perspective){return ApiResponse.success(perspective.isEmpty()?bookings.list(actor(auth),page,size):bookings.personalList(actor(auth),perspective,page,size));}
    /** 租客视角，上海时区的整月看房日历。 */
    @GetMapping("/api/bookings/calendar")
    public ApiResponse<java.util.List<Booking>> calendar(@RequestParam String month, Authentication auth) {
        return ApiResponse.success(bookings.calendar(actor(auth), month));
    }
    /** 查看预约详情及当前预约款去向。 */
    @GetMapping("/api/bookings/{id}") public ApiResponse<Booking> detail(@PathVariable long id,Authentication auth){return ApiResponse.success(bookings.detail(id,actor(auth)));}
    /** 按预约查询原租客可核对的奖励状态，其他身份不能替租客进入此入口。 */
    @GetMapping("/api/bookings/{id}/rewards")
    public ApiResponse<java.util.List<TenantReward>> tenantRewards(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(rewards.forTenant(id, actor(auth)));
    }
    /** 房东接受并保障预算。 */
    @PostMapping("/api/bookings/{id}/accept") public ApiResponse<Booking> accept(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(bookings.accept(id,body,actor(auth)));}
    /** 当事人取消预约，临近取消转人工。 */
    @PostMapping("/api/bookings/{id}/cancel") public ApiResponse<Booking> cancel(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(bookings.cancel(id,body,actor(auth)));}
    /** 已付款租客取得短期到场码。 */
    @PostMapping("/api/bookings/{id}/arrival-code") public ApiResponse<Code> code(@PathVariable long id,Authentication auth){return ApiResponse.success(bookings.code(id,actor(auth)));}
    /** 房东核验一次性到场码。 */
    @PostMapping("/api/bookings/{id}/verify") public ApiResponse<Booking> verify(@PathVariable long id,@Valid @RequestBody Verify body,Authentication auth){return ApiResponse.success(bookings.verify(id,body,actor(auth)));}
    /** 有效到场后明确不租并全退。 */
    @PostMapping("/api/bookings/{id}/not-renting") public ApiResponse<Booking> notRenting(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(bookings.notRenting(id,body,actor(auth)));}
    /** 双方提交解释或到场争议。 */
    @PostMapping("/api/bookings/{id}/explanations") public ApiResponse<Booking> explain(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(bookings.explain(id,body,actor(auth)));}
    /** 管理员核查争议预约。 */
    @PostMapping("/api/admin/bookings/{id}/review") public ApiResponse<Booking> reviewBooking(@PathVariable long id,@Valid @RequestBody Review body,Authentication auth){return ApiResponse.success(bookings.review(id,body,actor(auth)));}
    /** 房东确认租赁意向并独立预留完整成交奖励。 */
    @PostMapping("/api/bookings/{id}/intent") public ApiResponse<Intent> createIntent(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(leases.create(id,body,actor(auth)));}
    /** 读取本人意向和管理员队列。 */
    @GetMapping("/api/intents") public ApiResponse<PageResult<Intent>> intents(Authentication auth,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,
            @RequestParam(defaultValue="") String perspective,@RequestParam(required=false) Long focusId,
            @RequestParam(required=false) Long propertyId,@RequestParam(required=false) Long tenantUserId,
            @RequestParam(defaultValue="") String keyword) {
        if ("owner".equals(perspective)) return ApiResponse.success(leases.ownerIntents(actor(auth),page,size,propertyId,tenantUserId,keyword));
        if (propertyId!=null || tenantUserId!=null || !keyword.isBlank()) throw com.enjoyrent.common.business.BusinessRules.bad("筛选条件仅适用于房东意向");
        if ("tenant".equals(perspective)) return ApiResponse.success(leases.tenantSchedule(actor(auth),page,size,focusId));
        return ApiResponse.success(perspective.isEmpty()?leases.list(actor(auth),page,size):leases.personalList(actor(auth),perspective,page,size));
    }
    /** 查看按权限裁剪凭证的成交详情。 */
    @GetMapping("/api/intents/{id}") public ApiResponse<Intent> intent(@PathVariable long id,Authentication auth){return ApiResponse.success(leases.detail(id,actor(auth)));}
    /** 本人确认签约、首租付款并上传凭证。 */
    @PostMapping("/api/intents/{id}/confirm") public ApiResponse<Intent> confirm(@PathVariable long id,@Valid @RequestBody Confirm body,Authentication auth){return ApiResponse.success(leases.confirm(id,body,actor(auth)));}
    /** 待签约阶段取消意向。 */
    @PostMapping("/api/intents/{id}/cancel") public ApiResponse<Intent> cancelIntent(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(leases.cancel(id,body,actor(auth)));}
    /** 提交成交意向争议。 */
    @PostMapping("/api/intents/{id}/dispute") public ApiResponse<Intent> disputeIntent(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(leases.dispute(id,body,actor(auth)));}
    /** 管理员核查双方成交凭证。 */
    @PostMapping("/api/admin/intents/{id}/review") public ApiResponse<Intent> reviewIntent(@PathVariable long id,@Valid @RequestBody Decision body,Authentication auth){return ApiResponse.success(leases.review(id,body,actor(auth)));}
    /** 管理员登记已生效租赁解除，不自动追回收益。 */
    @PostMapping("/api/admin/intents/{id}/end") public ApiResponse<Intent> endIntent(@PathVariable long id,@Valid @RequestBody Action body,Authentication auth){return ApiResponse.success(leases.end(id,body,actor(auth)));}
    /** 查询独立到场与成交奖励及待结算收益。 */
    @GetMapping("/api/rewards") public ApiResponse<PageResult<Reward>> rewards(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,@RequestParam(defaultValue="") String perspective){return ApiResponse.success(perspective.isEmpty()?rewards.list(actor(auth),page,size):rewards.personalList(actor(auth),perspective,page,size));}
    /** 奖励关联方提交异议。 */
    @PostMapping("/api/rewards/{id}/dispute")
    public ApiResponse<Void> disputeReward(@PathVariable long id, @Valid @RequestBody Action body, Authentication auth) {
        rewards.dispute(id, body, actor(auth));
        return ApiResponse.success();
    }
    /** 管理员核查冻结奖励。 */
    @PostMapping("/api/admin/rewards/{id}/review")
    public ApiResponse<Void> reviewReward(@PathVariable long id, @Valid @RequestBody Decision body, Authentication auth) {
        rewards.review(id, body, actor(auth));
        return ApiResponse.success();
    }
    /** 完成独立申诉核查后手动冲正原奖励，原流水不可改删。 */
    @PostMapping("/api/admin/rewards/{id}/reverse")
    public ApiResponse<Void> reverseReward(@PathVariable long id,@Valid @RequestBody Decision body,Authentication auth){
        if(!Boolean.TRUE.equals(body.approve()))throw com.enjoyrent.common.business.BusinessRules.bad("请明确确认整笔奖励冲正");
        rewards.reverse(id,body,actor(auth));
        return ApiResponse.success();
    }
    /** 从安全链认证对象提取业务身份。 */
    private BusinessActor actor(Authentication auth){return BusinessActor.from(auth);}
}
