package com.enjoyrent.catalog.controller;

import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 房源HTTP控制器，分别提供匿名浏览、房东管理和管理员审核接口。将HTTP参数与已验证身份交给服务，并返回统一的业务响应。 */
@RestController @RequiredArgsConstructor
public class PropertyController {
    private final PropertyService service;

    /** 匿名分页浏览已审核并上架的房源。 */
    @GetMapping("/api/properties")
    public ApiResponse<PageResult<View>> browse(@RequestParam(defaultValue="") String city,
            @RequestParam(defaultValue="") String rentalMode, @RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="12") int size) {
        return ApiResponse.success(service.browse(city, rentalMode, q, page, size));
    }

    /** 匿名查看公开详情，隐藏详细地址及产权证明。 */
    @GetMapping("/api/properties/{id}")
    public ApiResponse<View> publicDetail(@PathVariable long id) { return ApiResponse.success(service.publicDetail(id)); }

    /** 匿名查看单个出租对象及同房源的其他房间。 */
    @GetMapping("/api/properties/{id}/units/{unitId}")
    public ApiResponse<PublicUnit> publicUnit(@PathVariable long id, @PathVariable long unitId) {
        return ApiResponse.success(service.publicUnit(id, unitId));
    }

    /** 已认证房东创建房源草稿。 */
    @PostMapping("/api/owner/properties")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<View> create(@Valid @RequestBody Write body, Authentication auth) {
        return ApiResponse.success(service.create(body, BusinessActor.from(auth)));
    }

    /** 房东保存新内容版本，旧版内容不覆盖。 */
    @PutMapping("/api/owner/properties/{id}")
    public ApiResponse<View> edit(@PathVariable long id, @Valid @RequestBody Edit body, Authentication auth) {
        return ApiResponse.success(service.edit(id, body, BusinessActor.from(auth)));
    }

    /** 房东提交当前版本审核。 */
    @PostMapping("/api/owner/properties/{id}/submit")
    public ApiResponse<View> submit(@PathVariable long id, @Valid @RequestBody Version body, Authentication auth) {
        return ApiResponse.success(service.submit(id, body, BusinessActor.from(auth)));
    }

    /** 房东设置已审核房源的上架或下架状态。 */
    @PutMapping("/api/owner/properties/{id}/publication")
    public ApiResponse<View> publish(@PathVariable long id, @Valid @RequestBody Publication body, Authentication auth) {
        return ApiResponse.success(service.publish(id, body, BusinessActor.from(auth)));
    }

    /** 房东分页读取本人房源。 */
    @GetMapping("/api/owner/properties")
    public ApiResponse<PageResult<View>> mine(Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.managed(BusinessActor.from(auth), false, "", page, size));
    }

    /** 房东读取本人完整房源。 */
    @GetMapping("/api/owner/properties/{id}")
    public ApiResponse<View> mineDetail(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.detail(id, BusinessActor.from(auth), false));
    }

    /** 房东分页读取本人房源的完整历史版本。 */
    @GetMapping("/api/owner/properties/{id}/revisions")
    public ApiResponse<PageResult<RevisionView>> mineHistory(@PathVariable long id, Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.history(id, BusinessActor.from(auth), false, page, size));
    }

    /** 管理员分页读取指定状态的房源队列。 */
    @GetMapping("/api/admin/properties")
    public ApiResponse<PageResult<View>> queue(Authentication auth,
            @RequestParam(defaultValue="PENDING") String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.managed(BusinessActor.from(auth), true, status, page, size));
    }

    /** 管理员读取审核所需的完整房源资料。 */
    @GetMapping("/api/admin/properties/{id}")
    public ApiResponse<View> adminDetail(@PathVariable long id, Authentication auth) {
        return ApiResponse.success(service.detail(id, BusinessActor.from(auth), true));
    }

    /** 管理员读取完整历史版本，以核对地址和结构变更。 */
    @GetMapping("/api/admin/properties/{id}/revisions")
    public ApiResponse<PageResult<RevisionView>> adminHistory(@PathVariable long id, Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.history(id, BusinessActor.from(auth), true, page, size));
    }

    /** 管理员审核当前待审版本并记录原因。 */
    @PostMapping("/api/admin/properties/{id}/review")
    public ApiResponse<View> review(@PathVariable long id, @Valid @RequestBody Review body, Authentication auth) {
        return ApiResponse.success(service.review(id, body, BusinessActor.from(auth)));
    }
}
