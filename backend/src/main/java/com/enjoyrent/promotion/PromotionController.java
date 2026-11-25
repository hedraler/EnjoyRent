package com.enjoyrent.promotion;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.PromotionContracts.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

/** 推广合作及社区HTTP入口，负责绑定校验后的请求与已认证身份。公开内容允许匿名读取，报价、来源与内容变更交由业务服务检查资源归属。 */
@RestController @RequiredArgsConstructor
public class PromotionController {
    private final PromotionService service;
    private final DiscoveryService discovery;
    /** 已登录用户本人确认规则并开通创作者身份，不要求预先具有创作者角色。 */
    @PostMapping("/api/me/creator-enrollment")
    public ApiResponse<Void> enroll(@Valid @RequestBody Enroll input,Authentication auth){service.enroll(input,BusinessActor.from(auth));return ApiResponse.success();}
    /** 创作者提交一次独立报价。 */
    @PostMapping("/api/cooperations")
    public ApiResponse<Cooperation> offer(@Valid @RequestBody Offer input,Authentication auth){return ApiResponse.success(service.offer(input,BusinessActor.from(auth)));}
    /** 查询本人参与的合作。 */
    @GetMapping("/api/cooperations")
    public ApiResponse<PageResult<Cooperation>> mine(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,@RequestParam(defaultValue="") String perspective){return ApiResponse.success(perspective.isEmpty()?service.mine(BusinessActor.from(auth),page,size):service.personalCooperations(BusinessActor.from(auth),perspective,page,size));}
    /** 对应房东接受或拒绝报价。 */
    @PostMapping("/api/cooperations/{id}/decision")
    public ApiResponse<Cooperation> decide(@PathVariable long id,@Valid @RequestBody Decision input,Authentication auth){return ApiResponse.success(service.decide(id,input,BusinessActor.from(auth)));}
    /** 合作双方取消授权，历史已接受预约不改归属。 */
    @PostMapping("/api/cooperations/{id}/revoke")
    public ApiResponse<Cooperation> revoke(@PathVariable long id,@Valid @RequestBody Hide input,Authentication auth){return ApiResponse.success(service.revoke(id,input,BusinessActor.from(auth)));}
    /** 公开搜索社区帖子。 */
    @GetMapping("/api/posts")
    public ApiResponse<PageResult<Post>> browse(@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size,Authentication auth){return ApiResponse.success(discovery.home(q,page,size,viewer(auth)));}
    /** 找房只展示有图片且当前房源、合作均有效的推广帖。 */
    @GetMapping("/api/discovery/posts")
    public ApiResponse<PageResult<Post>> find(@RequestParam(defaultValue="") String province,@RequestParam(defaultValue="") String city,@RequestParam(defaultValue="") String district,@RequestParam(defaultValue="") String q,@RequestParam(defaultValue="") String rentalMode,@RequestParam(required=false) Long minRentFen,@RequestParam(required=false) Long maxRentFen,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size,Authentication auth){return ApiResponse.success(discovery.find(province,city,district,q,rentalMode,minRentFen,maxRentFen,page,size,viewer(auth)));}
    /** 记录登录用户成功读取的帖子，不触发推广归因。 */
    @PutMapping("/api/posts/{id}/view")
    public ApiResponse<Void> viewPost(@PathVariable long id,Authentication auth){discovery.viewPost(id,BusinessActor.from(auth));return ApiResponse.success();}
    /** 记录登录用户成功读取的房源，不接受客户端声明其他用户身份。 */
    @PutMapping("/api/properties/{id}/view")
    public ApiResponse<Void> viewProperty(@PathVariable long id,Authentication auth){discovery.viewProperty(id,BusinessActor.from(auth));return ApiResponse.success();}
    /** 公开读取可附带安全链验证的JWT，匿名身份不读取历史。 */
    private BusinessActor viewer(Authentication auth){return auth instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken?BusinessActor.from(auth):null;}
    /** 匿名读取公开帖子与房源卡。 */
    @GetMapping("/api/posts/{id}")
    public ApiResponse<Post> detail(@PathVariable long id){return ApiResponse.success(service.detail(id));}
    /** 登录作者发布图文帖子。 */
    @PostMapping("/api/posts")
    public ApiResponse<Post> publish(@Valid @RequestBody PostInput input,Authentication auth){return ApiResponse.success(service.publish(input,BusinessActor.from(auth)));}
    /** 作者或管理员隐藏内容并保留处理原因。 */
    @PostMapping("/api/posts/{id}/hide")
    public ApiResponse<Void> hide(@PathVariable long id,@Valid @RequestBody Hide input,Authentication auth){service.hide(id,input,BusinessActor.from(auth));return ApiResponse.success();}
    /** 登录用户主动访问卡片时记录来源，不接受创作者ID参数。 */
    @PostMapping("/api/posts/{id}/touch")
    public ApiResponse<Map<String,Boolean>> touch(@PathVariable long id,Authentication auth){return ApiResponse.success(Map.of("recorded",service.touch(id,BusinessActor.from(auth))));}
}
