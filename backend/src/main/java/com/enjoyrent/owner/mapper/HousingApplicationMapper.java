package com.enjoyrent.owner.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.owner.model.HousingApplication;
import org.apache.ibatis.annotations.*;

/** 私有产权认证记录的数据访问入口，支持按幂等键、首套身份申请和审核队列查询。 */
@Mapper
public interface HousingApplicationMapper extends BaseMapper<HousingApplication> {
    /** 在账号锁之后重新读取产权决定，防止并发审核覆盖。 */
    @Select("SELECT * FROM owner_housing_application WHERE id=#{id} FOR UPDATE")
    HousingApplication lock(long id);

    /** 读取同一次提交，包含已审结的记录。 */
    @Select("SELECT * FROM owner_housing_application WHERE applicant_user_id=#{user} AND request_id=#{key}")
    HousingApplication submitted(@Param("user") long user, @Param("key") String key);

    /** 身份审核与住房审核通过此唯一关联找到同组的首套住房。 */
    @Select("SELECT * FROM owner_housing_application WHERE identity_application_id=#{id}")
    HousingApplication firstHousing(long id);

    /** 读取稳定身份姓名供已认证房东再次核对产权人。 */
    @Select("SELECT v.legal_name FROM owner_profile p JOIN verified_owner v ON v.id=p.verified_owner_id WHERE p.user_id=#{user}")
    String verifiedName(long user);

    /** 统计本人已提交且仍有效的同证号申请，首次身份被拒的记录不妨碍重报。 */
    @Select("""
            SELECT COUNT(*) FROM owner_housing_application h LEFT JOIN owner_application i ON i.id=h.identity_application_id
            WHERE h.applicant_user_id=#{user} AND h.certificate_number=#{number} AND h.status!='REJECTED'
                AND h.property_location=#{location} AND (i.id IS NULL OR i.status!='REJECTED')
            """)
    int openCertificate(@Param("user") long user, @Param("number") String number, @Param("location") String location);
}
