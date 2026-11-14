package com.enjoyrent.catalog.controller;

import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.catalog.service.PropertyService;
import com.enjoyrent.common.api.*;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 房源HTTP控制器，分别提供匿名浏览、房东管理和管理员审核接口。将HTTP参数与已验证身份交给服务，响应禁止缓存以免保留私有内容或已下架页面。 */
@RestController @RequiredArgsConstructor
public class PropertyController {
    private final PropertyService service;

    /** 匿名分页浏览已审核并上架的房源。 */
    @GetMapping("/api/properties")
    public ResponseEntity<ApiResponse<PageResult<View>>> browse(@RequestParam(defaultValue="") String city,
            @RequestParam(defaultValue="") String rentalMode, @RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="12") int size) {
        return ok(service.browse(city, rentalMode, q, page, size));
    }

    /** 匿名查看公开详情，隐藏详细地址及产权证明。 */
    @GetMapping("/api/properties/{id}")
    public ResponseEntity<ApiResponse<View>> publicDetail(@PathVariable long id) { return ok(service.publicDetail(id)); }

    /** 已认证房东创建房源草稿。 */
    @PostMapping("/api/owner/properties")
    public ResponseEntity<ApiResponse<View>> create(@Valid @RequestBody Write body, Authentication auth) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.create(body, BusinessActor.from(auth))));
    }

    /** 房东保存新内容版本，旧版内容不覆盖。 */
    @PutMapping("/api/owner/properties/{id}")
    public ResponseEntity<ApiResponse<View>> edit(@PathVariable long id, @Valid @RequestBody Edit body, Authentication auth) {
        return ok(service.edit(id, body, BusinessActor.from(auth)));
    }

    /** 房东提交当前版本审核。 */
    @PostMapping("/api/owner/properties/{id}/submit")
    public ResponseEntity<ApiResponse<View>> submit(@PathVariable long id, @Valid @RequestBody Version body, Authentication auth) {
        return ok(service.submit(id, body, BusinessActor.from(auth)));
    }

    /** 房东设置已审核房源的上架或下架状态。 */
    @PutMapping("/api/owner/properties/{id}/publication")
    public ResponseEntity<ApiResponse<View>> publish(@PathVariable long id, @Valid @RequestBody Publication body, Authentication auth) {
        return ok(service.publish(id, body, BusinessActor.from(auth)));
    }

    /** 房东分页读取本人房源。 */
    @GetMapping("/api/owner/properties")
    public ResponseEntity<ApiResponse<PageResult<View>>> mine(Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ok(service.managed(BusinessActor.from(auth), false, "", page, size));
    }

    /** 房东读取本人完整房源。 */
    @GetMapping("/api/owner/properties/{id}")
    public ResponseEntity<ApiResponse<View>> mineDetail(@PathVariable long id, Authentication auth) {
        return ok(service.detail(id, BusinessActor.from(auth), false));
    }

    /** 房东分页读取本人房源的完整历史版本。 */
    @GetMapping("/api/owner/properties/{id}/revisions")
    public ResponseEntity<ApiResponse<PageResult<RevisionView>>> mineHistory(@PathVariable long id, Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ok(service.history(id, BusinessActor.from(auth), false, page, size));
    }

    /** 管理员分页读取指定状态的房源队列。 */
    @GetMapping("/api/admin/properties")
    public ResponseEntity<ApiResponse<PageResult<View>>> queue(Authentication auth,
            @RequestParam(defaultValue="PENDING") String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ok(service.managed(BusinessActor.from(auth), true, status, page, size));
    }

    /** 管理员读取审核所需的完整房源资料。 */
    @GetMapping("/api/admin/properties/{id}")
    public ResponseEntity<ApiResponse<View>> adminDetail(@PathVariable long id, Authentication auth) {
        return ok(service.detail(id, BusinessActor.from(auth), true));
    }

    /** 管理员读取完整历史版本，以核对地址和结构变更。 */
    @GetMapping("/api/admin/properties/{id}/revisions")
    public ResponseEntity<ApiResponse<PageResult<RevisionView>>> adminHistory(@PathVariable long id, Authentication auth,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="10") int size) {
        return ok(service.history(id, BusinessActor.from(auth), true, page, size));
    }

    /** 管理员审核当前待审版本并记录原因。 */
    @PostMapping("/api/admin/properties/{id}/review")
    public ResponseEntity<ApiResponse<View>> review(@PathVariable long id, @Valid @RequestBody Review body, Authentication auth) {
        return ok(service.review(id, body, BusinessActor.from(auth)));
    }

    /** 为房源查询和状态变更生成禁止缓存的统一成功响应。 */
    private <T> ResponseEntity<ApiResponse<T>> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(data));
    }
}
