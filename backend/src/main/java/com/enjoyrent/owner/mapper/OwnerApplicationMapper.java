package com.enjoyrent.owner.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.owner.model.OwnerApplication;
import org.apache.ibatis.annotations.*;

/** 房东申请的数据访问接口，提供申请持久化及申请人和审核记录锁。通过行锁与数据库唯一约束避免重复提交、重复审核。 */
@Mapper
public interface OwnerApplicationMapper extends BaseMapper<OwnerApplication> {
    /** 锁定已有申请人账号，串行化同账号的申请与审核。 */
    @Select("SELECT id FROM app_user WHERE id=#{id} AND enabled=TRUE FOR UPDATE")
    Long lockUser(long id);

    /** 锁定申请记录，审核状态必须在锁内重新判断。 */
    @Select("SELECT * FROM owner_application WHERE id=#{id} FOR UPDATE")
    OwnerApplication lock(long id);

    /** 查找账号已关联的稳定产权人身份。 */
    @Select("SELECT verified_owner_id FROM owner_profile WHERE user_id=#{userId}")
    Long verifiedOwner(long userId);

    /** 为审核通过的账号建立身份关联。 */
    @Insert("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(#{userId},#{ownerId})")
    int link(@Param("userId") long userId, @Param("ownerId") long ownerId);

    /** 幂等授予OWNER角色，不允许请求指定其他角色。 */
    @Insert("INSERT INTO user_role(user_id,role) VALUES(#{userId},'OWNER') ON DUPLICATE KEY UPDATE role='OWNER'")
    int grantOwner(long userId);
}
