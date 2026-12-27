package com.enjoyrent.owner.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.owner.model.VerifiedOwner;
import org.apache.ibatis.annotations.*;

/** 已核实产权人的数据访问接口，按唯一证件摘要复用稳定身份。唯一键处理不同申请并发审核时的身份合并，不修改已存在的核实姓名。 */
@Mapper
public interface VerifiedOwnerMapper extends BaseMapper<VerifiedOwner> {
    /** 创建或复用证件摘要对应的身份，具体姓名一致性由业务层核对。 */
    @Insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(#{hash},#{name}) ON DUPLICATE KEY UPDATE id=id")
    @Insert(databaseId="postgresql",value="INSERT INTO verified_owner(identity_hash,legal_name) VALUES(#{hash},#{name}) ON CONFLICT(identity_hash) DO NOTHING")
    int ensure(@Param("hash") String hash, @Param("name") String name);

    /** 锁定已存在的稳定身份以完成姓名与关联校验。 */
    @Select("SELECT * FROM verified_owner WHERE identity_hash=#{hash} FOR UPDATE")
    VerifiedOwner byHash(String hash);

    /** 产权后审时沿用身份审核的行锁，串行核验同一产权人的账号关联与授权。 */
    @Select("SELECT id FROM verified_owner WHERE id=#{id} FOR UPDATE")
    Long lockById(long id);
}
