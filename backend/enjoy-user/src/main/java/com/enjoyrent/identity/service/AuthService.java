package com.enjoyrent.identity.service;

import com.enjoyrent.identity.dto.RegisterRequest;
import com.enjoyrent.identity.dto.RegisterResponse;
import com.enjoyrent.identity.mapper.AppUserMapper;
import com.enjoyrent.identity.mapper.UserRoleMapper;
import com.enjoyrent.identity.model.AppUser;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import com.enjoyrent.identity.mail.RegistrationCodes;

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

    private final RegistrationCodes codes;
    private final PublicProfiles profiles;
    private final TransactionTemplate transactions;

    public RegisterResponse register(RegisterRequest request) {
        try {
            var response=transactions.execute(status->codes.consume(request)
                    .map(address->create(request,address)).orElse(null));
            if(response==null)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"验证码无效或过期，请重新获取");
            return response;
        } catch (DuplicateKeyException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"无法使用这些资料注册，请修改或登录");
        }
    }

    private RegisterResponse create(RegisterRequest request, String address) {
        AppUser user = new AppUser();
        user.setUsername(request.username());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setEnabled(true);
        if(appUserMapper.insert(user)!=1 || userRoleMapper.insertRole(user.getId(),"TENANT")!=1)
            throw new IllegalStateException("账号创建失败");
        codes.bind(user.getId(),address);
        profiles.changed(user.getId());
        return new RegisterResponse(user.getId(),user.getUsername(),List.of("TENANT"));
    }
}
