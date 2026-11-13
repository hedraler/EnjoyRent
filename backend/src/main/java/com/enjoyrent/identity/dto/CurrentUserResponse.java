package com.enjoyrent.identity.dto;

import java.util.List;

/**
 * 当前账号的公开信息，用于登录、刷新和当前用户查询的响应，不包含密码哈希。
 *
 * @param id 用户ID
 * @param username 用户名
 * @param roles 数据库中当前授予的角色列表
 */
public record CurrentUserResponse(Long id, String username, List<String> roles) {
}
