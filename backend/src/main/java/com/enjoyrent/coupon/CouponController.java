package com.enjoyrent.coupon;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static com.enjoyrent.coupon.Coupons.*;

/** 房东管理和租客优惠券接口。身份、发行方和每张券的所有者均从服务端取得。 */
@RestController
@RequiredArgsConstructor
public class CouponController {
    private final CouponCampaigns owners;
    private final TenantCoupons tenants;
    private static final String OWNER="/api/owner/coupon-campaigns";

    /** 分页读取当前房东的活动及领取、核销统计。 */
    @GetMapping(OWNER)
    public ApiResponse<PageResult<Campaign>> list(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size) {
        return ApiResponse.success(owners.list(BusinessActor.from(auth),page,size));
    }
    /** 创建草稿。 */
    @PostMapping(OWNER)
    public ApiResponse<Campaign> create(@Valid @RequestBody Draft d,Authentication auth) {
        return ApiResponse.success(owners.save(null,d,BusinessActor.from(auth)));
    }
    /** 更新本人草稿，要求版本一致。 */
    @PutMapping(OWNER+"/{id}")
    public ApiResponse<Campaign> edit(@PathVariable long id,@Valid @RequestBody Draft d,Authentication auth) {
        return ApiResponse.success(owners.save(id,d,BusinessActor.from(auth)));
    }
    /** 发布并打开已准备就绪的领取入口。 */
    @PostMapping(OWNER+"/{id}/publish")
    public ApiResponse<Campaign> publish(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(owners.publish(id,BusinessActor.from(auth)));
    }
    /** 停止接受新领取请求，保留在途任务和已发的券。 */
    @PostMapping(OWNER+"/{id}/stop")
    public ApiResponse<Campaign> stop(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(owners.stop(id,BusinessActor.from(auth)));
    }
    /** 核对任务与账实库存，证据完整时才恢复入口。 */
    @PostMapping(OWNER+"/{id}/reconcile")
    public ApiResponse<Campaign> repair(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(owners.repair(id,BusinessActor.from(auth)));
    }
    /** 查询经审核公开房源对应的优惠券活动。 */
    @GetMapping("/api/properties/{id}/coupons")
    public ApiResponse<List<Offer>> offers(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(tenants.offers(id,auth==null?null:BusinessActor.from(auth)));
    }
    /** 接受当前租客的领取请求。 */
    @PostMapping("/api/coupon-campaigns/{id}/claims")
    public ApiResponse<Result> claim(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(tenants.claim(id,BusinessActor.from(auth)));
    }
    /** 查询本人指定的领取结果。 */
    @GetMapping("/api/coupon-campaigns/{id}/claims/{claimId}")
    public ApiResponse<Result> result(@PathVariable long id,@PathVariable UUID claimId,Authentication auth) {
        return ApiResponse.success(tenants.result(id,claimId,BusinessActor.from(auth)));
    }
    /** 查询本人的券包。 */
    @GetMapping("/api/me/coupons")
    public ApiResponse<PageResult<Ticket>> wallet(Authentication auth,@RequestParam(defaultValue="ALL") String status,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size) {
        return ApiResponse.success(tenants.wallet(BusinessActor.from(auth),status,page,size));
    }
    /** 首期租金确认页查询当前账单可选券。 */
    @GetMapping("/api/me/rent-bills/{id}/coupons")
    public ApiResponse<List<Ticket>> forBill(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(tenants.forBill(id,BusinessActor.from(auth)));
    }
}
