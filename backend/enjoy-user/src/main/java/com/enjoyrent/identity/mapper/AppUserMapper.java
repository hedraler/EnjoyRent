package com.enjoyrent.identity.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.identity.model.AppUser;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户账号表app_user的数据访问接口，负责映射AppUser实体并提供账号持久化操作。
 * 通过MyBatis-Plus的BaseMapper提供插入、按ID查询及条件查询等能力，供注册、登录和请求身份校验使用。
 */
@Mapper
public interface AppUserMapper extends BaseMapper<AppUser> {
}