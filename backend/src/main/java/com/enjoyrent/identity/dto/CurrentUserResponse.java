package com.enjoyrent.identity.dto;

import java.util.List;

/**
 * 当前账号公开信息的响应数据，承载用户ID、用户名和最新角色列表。
 * 供登录、刷新及当前用户查询接口返回账号信息，不包含密码或密码哈希。
 *
 * @param id 用户ID
 * @param username 用户名
 * @param roles 数据库中当前授予的角色列表
 */
public record CurrentUserResponse(Long id, String username, List<String> roles) {
}
