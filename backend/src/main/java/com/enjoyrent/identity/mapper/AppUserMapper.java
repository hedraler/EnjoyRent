package com.enjoyrent.identity.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.identity.model.AppUser;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户账号的数据库访问入口。
 * BaseMapper 提供 insert、selectById 等基础操作。
 */
@Mapper
public interface AppUserMapper extends BaseMapper<AppUser> {
}