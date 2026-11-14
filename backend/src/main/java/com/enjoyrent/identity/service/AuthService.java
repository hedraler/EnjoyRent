package com.enjoyrent.identity.service;

import com.enjoyrent.identity.dto.RegisterRequest;
import com.enjoyrent.identity.dto.RegisterResponse;
import com.enjoyrent.identity.exception.UsernameAlreadyExistsException;
import com.enjoyrent.identity.mapper.AppUserMapper;
import com.enjoyrent.identity.mapper.UserRoleMapper;
import com.enjoyrent.identity.model.AppUser;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 账号注册业务服务，负责对密码进行哈希处理、保存账号并授予默认TENANT角色。
 * 将账号和角色写入放在同一数据库事务内，并把用户名唯一约束冲突转换为业务异常；返回结果不包含密码信息。
 */
@Service
@RequiredArgsConstructor
public class AuthService {

    // Lombok 为这些 final 字段生成构造方法，由 Spring 注入依赖。
    private final AppUserMapper appUserMapper;
    private final UserRoleMapper userRoleMapper;
    private final PasswordEncoder passwordEncoder;

    /**
     * 注册账号并授予默认租客角色。
     * 账号和角色在同一事务内保存。
     */
    @Transactional
    public RegisterResponse register(RegisterRequest request) {
        AppUser user = new AppUser();
        user.setUsername(request.username());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setEnabled(true);

        try {
            // 自增ID会在插入成功后回填到 user.id。
            int inserted = appUserMapper.insert(user);
            if (inserted != 1) {
                throw new IllegalStateException("用户账号保存失败");
            }
        } catch (DuplicateKeyException exception) {
            // 当前账号插入不指定ID，唯一冲突来自用户名唯一索引。
            throw new UsernameAlreadyExistsException(exception);
        }

        // 注册角色由后端固定，不能让请求自行指定管理员等角色。
        int insertedRoles = userRoleMapper.insertRole(user.getId(), "TENANT");
        if (insertedRoles != 1) {
            throw new IllegalStateException("用户默认角色保存失败");
        }

        // 只返回公开字段，不返回密码及哈希。
        return new RegisterResponse(
                user.getId(),
                user.getUsername(),
                List.of("TENANT")
        );
    }
}