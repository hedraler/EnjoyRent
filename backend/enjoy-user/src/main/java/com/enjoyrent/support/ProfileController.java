package com.enjoyrent.support;
import com.enjoyrent.support.ProfileContracts.*;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** 个人资料与验证邮箱相互独立。 */
@RestController @RequiredArgsConstructor
public class ProfileController {
    private final ProfileService service;
    /** 读取本人展示资料。 */
    @GetMapping("/api/profile") public ApiResponse<Profile> profile(Authentication auth){return ApiResponse.success(service.profile(BusinessActor.from(auth)));}
    /** 更新本人资料，不接受角色或实名字段。 */
    @PutMapping("/api/profile") public ApiResponse<Profile> profile(@Valid @RequestBody ProfileUpdate body,Authentication auth){return ApiResponse.success(service.updateProfile(body,BusinessActor.from(auth)));}
}
