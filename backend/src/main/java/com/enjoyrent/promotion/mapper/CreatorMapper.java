package com.enjoyrent.promotion.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 管理员通过申请时，在审核事务内保存创作者档案并追加角色。 */
@Mapper
public interface CreatorMapper {

    /** 保存本次通过审核的展示资料及申请人同意的规则版本。 */
    @Insert(
            """
            INSERT INTO creator_profile(user_id, display_name, bio, rules_version)
            VALUES(#{userId}, #{displayName}, #{bio}, #{rulesVersion})
            ON DUPLICATE KEY UPDATE display_name=VALUES(display_name), bio=VALUES(bio), rules_version=VALUES(rules_version)
            """)
    int saveProfile(
            @Param("userId") long userId,
            @Param("displayName") String displayName,
            @Param("bio") String bio,
            @Param("rulesVersion") String rulesVersion);

    /** 幂等授予创作者角色，不变更其他角色。 */
    @Insert(
            """
            INSERT INTO user_role(user_id, role) VALUES(#{userId}, 'CREATOR')
            ON DUPLICATE KEY UPDATE role=role
            """)
    int grantRole(long userId);
}
