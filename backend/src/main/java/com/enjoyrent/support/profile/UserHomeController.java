package com.enjoyrent.support.profile;

import com.enjoyrent.common.api.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.support.profile.UserHomeContracts.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;

/** 通用个人主页接口，公开资料与本人私有记录在服务端区分权限。 */
@RestController @RequiredArgsConstructor
public class UserHomeController {
    private final UserHomeService service;
    /** 公开读取启用用户的主页头部。 */
    @GetMapping("/api/users/{id}/home")
    public ApiResponse<Home> home(@PathVariable long id){return ApiResponse.success(service.home(id));}
    /** 公开读取指定用户已发布帖子，可选登录仅影响本人点赞状态。 */
    @GetMapping("/api/users/{id}/home/posts")
    public ApiResponse<PageResult<HomePost>> posts(@PathVariable long id,Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="15") int size){return ApiResponse.success(service.posts(id,auth instanceof JwtAuthenticationToken?BusinessActor.from(auth).userId():null,page,size));}
    /** 本人的帖子列表包含下架内容，不允许指定其他作者。 */
    @GetMapping("/api/me/home/posts")
    public ApiResponse<PageResult<HomePost>> mine(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="15") int size){return ApiResponse.success(service.mine(BusinessActor.from(auth),page,size));}
    /** 本人的点赞历史不通过他人主页开放。 */
    @GetMapping("/api/me/liked-posts")
    public ApiResponse<PageResult<HomePost>> liked(Authentication auth,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="15") int size){return ApiResponse.success(service.liked(BusinessActor.from(auth),page,size));}
}
