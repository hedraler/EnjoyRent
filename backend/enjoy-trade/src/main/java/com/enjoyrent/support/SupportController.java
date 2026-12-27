package com.enjoyrent.support;
import com.enjoyrent.support.SupportContracts.*;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 本人申诉、管理员核查及历史预约款查询。 */
@RestController @RequiredArgsConstructor
public class SupportController {
    private final SupportService service;
    /** 创建内容举报或业务运营申诉。 */
    @PostMapping("/api/support-cases") public ApiResponse<Case> report(@Valid @RequestBody Report body,Authentication auth){return ApiResponse.success(service.report(body,actor(auth)));}
    /** 本人查询申诉，管理员查询运营队列。 */
    @GetMapping("/api/support-cases") public ApiResponse<PageResult<Case>> cases(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size){return ApiResponse.success(service.cases(actor(auth),page,size));}
    /** 个人页固定为本人提交的工单，管理员进入用户端也不扩大范围。 */
    @GetMapping("/api/me/support-cases")
    public ApiResponse<PageResult<Case>> myCases(Authentication auth, @RequestParam(defaultValue="1") int page,
                                                  @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.myCases(actor(auth),page,size));
    }
    /** 从个人结案通知直达工单，编号不能代替提交人身份。 */
    @GetMapping("/api/me/support-cases/{id}")
    public ApiResponse<Case> myCase(@PathVariable long id,Authentication auth) {
        return ApiResponse.success(service.myCase(id,actor(auth)));
    }
    /** 管理员留存独立核查结论。 */
    @PostMapping("/api/admin/support-cases/{id}/resolve") public ApiResponse<Void> resolve(@PathVariable long id,@Valid @RequestBody Resolve body,Authentication auth){service.resolve(id,body,actor(auth));return ApiResponse.success();}
    /** 本人及管理员查询独立预约款流水。 */
    @GetMapping("/api/deposit-transactions") public ApiResponse<PageResult<Deposit>> deposits(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size){return ApiResponse.success(service.deposits(actor(auth),page,size));}
    /** 个人预约款记录只包含本人作为房东或租客参与的预约。 */
    @GetMapping("/api/me/deposit-transactions")
    public ApiResponse<PageResult<Deposit>> myDeposits(Authentication auth, @RequestParam(defaultValue="1") int page,
                                                       @RequestParam(defaultValue="10") int size) {
        return ApiResponse.success(service.myDeposits(actor(auth),page,size));
    }
    /** 从安全链提取业务身份。 */
    private BusinessActor actor(Authentication auth){return BusinessActor.from(auth);}
}
