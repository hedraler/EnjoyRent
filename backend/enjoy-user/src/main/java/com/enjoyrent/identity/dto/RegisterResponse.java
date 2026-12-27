package com.enjoyrent.identity.dto;

import java.util.List;

/**
 * 账号注册成功的响应数据，承载新建用户的ID、用户名和后端授予的角色列表。
 * 供注册接口返回账号创建结果，不包含密码及密码哈希。
 *
 * @param id       后端生成的用户ID
 * @param username 用户名
 * @param roles    后端授予的角色列表
 */
public record RegisterResponse(
        Long id,
        String username,
        List<String> roles
) {
}