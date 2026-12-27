package com.enjoyrent.identity.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.List;

/**
 * 用户角色表user_role的数据访问接口，负责按用户ID查询角色列表和新增角色关联。
 * 为注册时授予默认角色，以及登录响应和实时权限检查读取最新角色提供数据库操作。
 */
@Mapper
public interface UserRoleMapper {

    /**
     * 按用户ID查询已授予的角色，并按角色编码排序，供登录响应和实时授权使用。
     *
     * @param userId 要查询角色的用户ID
     * @return 用户当前角色列表，没有角色时为空列表
     */
    @Select("SELECT role FROM user_role WHERE user_id = #{userId} ORDER BY role")
    List<String> findRoles(@Param("userId") Long userId);

    /**
     * 为指定用户添加角色。
     *
     * @param userId 用户ID，来自后端创建的账号
     * @param role   角色编码，由业务服务决定
     * @return 插入的行数，正常应为1
     */
    @Insert("""
            INSERT INTO user_role (user_id, role)
            VALUES (#{userId}, #{role})
            """)
    int insertRole(
            @Param("userId") Long userId,
            @Param("role") String role
    );


}
