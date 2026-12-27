package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.security.BusinessActor;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/** 两个浮窗只接收分页、关键词和本次打开的快照令牌。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/owner/workspace/intents")
public class OwnerIntentOptionsController {
    private final OwnerIntentOptions options;

    /** 读取本人账号名下房源。 */
    @GetMapping("/property-options")
    public ApiResponse<OwnerIntentOptions.Options> properties(Authentication auth, @RequestParam(required=false) UUID snapshotToken,
            @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="5") int size) {
        return ApiResponse.success(options.page(BusinessActor.from(auth), true, snapshotToken, q, page, size));
    }

    /** 读取与本人有过意向的租客。 */
    @GetMapping("/tenant-options")
    public ApiResponse<OwnerIntentOptions.Options> tenants(Authentication auth, @RequestParam(required=false) UUID snapshotToken,
            @RequestParam(defaultValue="") String q, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="5") int size) {
        return ApiResponse.success(options.page(BusinessActor.from(auth), false, snapshotToken, q, page, size));
    }
}
