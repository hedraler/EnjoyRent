package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.service.CommunityPostService;
import com.enjoyrent.promotion.service.CooperationService;
import com.enjoyrent.promotion.service.DiscoveryService;
import com.enjoyrent.promotion.service.PromotionSourceService;
import com.enjoyrent.promotion.ranking.PostIdBloom;
import org.springframework.beans.factory.annotation.Autowired;
import static com.enjoyrent.common.business.BusinessRules.missing;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 推广合作及社区HTTP入口，负责参数绑定、校验和认证身份提取。权限及状态转换由对应业务服务处理。 */
@RestController
@RequiredArgsConstructor
public class PromotionController {

    private final CooperationService cooperations;
    private final CommunityPostService posts;
    @Autowired(required=false) private PostIdBloom postIds;
    private final PromotionSourceService sources;
    private final DiscoveryService discovery;

    /** 创作者提交一次独立报价。 */
    @PostMapping("/api/cooperations")
    public ApiResponse<Cooperation> offer(@Valid @RequestBody Offer input, Authentication auth) {
        return ApiResponse.success(cooperations.offer(input, BusinessActor.from(auth)));
    }

    /** 查询本人参与的合作，可选择房东或创作者视角。 */
    @GetMapping("/api/cooperations")
    public ApiResponse<PageResult<Cooperation>> mine(
            Authentication auth,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "") String perspective) {
        BusinessActor actor = BusinessActor.from(auth);
        PageResult<Cooperation> result;
        if (perspective.isEmpty()) {
            result = cooperations.mine(actor, page, size);
        } else {
            result = cooperations.personalCooperations(actor, perspective, page, size);
        }
        return ApiResponse.success(result);
    }

    /** 房东接受或拒绝对应报价。 */
    @PostMapping("/api/cooperations/{id}/decision")
    public ApiResponse<Cooperation> decide(
            @PathVariable long id, @Valid @RequestBody Decision input, Authentication auth) {
        return ApiResponse.success(cooperations.decide(id, input, BusinessActor.from(auth)));
    }

    /** 合作双方取消授权，历史已接受预约不改归属。 */
    @PostMapping("/api/cooperations/{id}/revoke")
    public ApiResponse<Cooperation> revoke(
            @PathVariable long id, @Valid @RequestBody Hide input, Authentication auth) {
        return ApiResponse.success(cooperations.revoke(id, input, BusinessActor.from(auth)));
    }

    /** 公开搜索社区帖子，登录访问者附带本人已读状态。 */
    @GetMapping("/api/posts")
    public ApiResponse<PageResult<Post>> browse(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "12") int size,
            Authentication auth) {
        return ApiResponse.success(discovery.home(q, page, size, viewer(auth)));
    }

    /** 匿名分页读取与当前出租单元关联的公开帖子。 */
    @GetMapping("/api/properties/{id}/units/{unitId}/posts")
    public ApiResponse<PageResult<UnitPostSummary>> unitPosts(
            @PathVariable long id, @PathVariable long unitId,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "6") int size) {
        return ApiResponse.success(discovery.unitPosts(id, unitId, page, size));
    }

    /** 找房只展示带图且当前房源和合作均有效的推广帖。 */
    @GetMapping("/api/discovery/posts")
    public ApiResponse<PageResult<Post>> find(
            @RequestParam(defaultValue = "") String province,
            @RequestParam(defaultValue = "") String city,
            @RequestParam(defaultValue = "") String district,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String rentalMode,
            @RequestParam(required = false) Long minRentFen,
            @RequestParam(required = false) Long maxRentFen,
            @RequestParam(defaultValue = "latest") String sort,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "12") int size,
            Authentication auth) {
        return ApiResponse.success(
                discovery.find(
                        province,
                        city,
                        district,
                        q,
                        rentalMode,
                        minRentFen,
                        maxRentFen,
                        sort,
                        page,
                        size,
                        viewer(auth)));
    }

    /** 记录登录用户成功读取的帖子，不触发推广归因。 */
    @PutMapping("/api/posts/{id}/view")
    public ApiResponse<Void> viewPost(@PathVariable long id, Authentication auth) {
        discovery.viewPost(id, BusinessActor.from(auth));
        return ApiResponse.success();
    }

    /** 记录本人成功读取的房源，不接受其他用户身份参数。 */
    @PutMapping("/api/properties/{id}/view")
    public ApiResponse<Void> viewProperty(@PathVariable long id, Authentication auth) {
        discovery.viewProperty(id, BusinessActor.from(auth));
        return ApiResponse.success();
    }

    /** 从已验证JWT读取可选访问者，匿名不查询本人历史。 */
    private BusinessActor viewer(Authentication auth) {
        if (auth instanceof JwtAuthenticationToken) {
            return BusinessActor.from(auth);
        }
        return null;
    }

    /** 匿名读取公开帖子及房源卡。 */
    @GetMapping("/api/posts/{id}")
    public ApiResponse<Post> detail(@PathVariable long id) {
        if (id <= 0) throw missing();
        // Keep negatives and rejected loads outside the transaction which acquires a MySQL connection.
        return ApiResponse.success(postIds == null ? posts.detail(id) : postIds.read(id, () -> posts.detail(id)));
    }

    /** 登录作者发布图文帖子。 */
    @PostMapping("/api/posts")
    public ApiResponse<Post> publish(@Valid @RequestBody PostInput input, Authentication auth) {
        return ApiResponse.success(posts.publish(input, BusinessActor.from(auth)));
    }

    /** 创作者中心发布推广帖，服务层强制验证本人有效合作，允许不上传帖子图片。 */
    @PostMapping("/api/creator/posts")
    public ApiResponse<Post> publishPromotion(@Valid @RequestBody PostInput input, Authentication auth) {
        return ApiResponse.success(posts.publishPromotion(input, BusinessActor.from(auth)));
    }

    /** 作者或管理员隐藏帖子并保存处理原因。 */
    @PostMapping("/api/posts/{id}/hide")
    public ApiResponse<Void> hide(
            @PathVariable long id, @Valid @RequestBody Hide input, Authentication auth) {
        posts.hide(id, input, BusinessActor.from(auth));
        return ApiResponse.success();
    }

    /** 登录用户主动打开卡片时记录来源，不接受受益人参数。 */
    @PostMapping("/api/posts/{id}/touch")
    public ApiResponse<Map<String, Boolean>> touch(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(Map.of("recorded", sources.touch(id, BusinessActor.from(auth))));
    }
}
