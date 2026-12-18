package com.enjoyrent.owner.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.owner.model.HousingApplication;
import java.util.List;
import org.apache.ibatis.annotations.*;

/** 私有产权认证记录的数据访问入口，支持按幂等键、首套身份申请和审核队列查询。 */
@Mapper
public interface HousingApplicationMapper extends BaseMapper<HousingApplication> {
    /** 首套取关联身份的核实结果，新增住房取申请人现有的产权人档案。以审核人账号联查，不新增逐项查询。 */
    @Select("""
            SELECT h.*, (h.applicant_user_id=#{reviewer} OR reviewer.user_id IS NOT NULL) AS review_blocked
            FROM owner_housing_application h
            LEFT JOIN owner_application identity_row ON identity_row.id=h.identity_application_id
            LEFT JOIN owner_profile applicant ON h.identity_application_id IS NULL AND applicant.user_id=h.applicant_user_id
            LEFT JOIN owner_profile reviewer ON reviewer.user_id=#{reviewer}
                AND reviewer.verified_owner_id=COALESCE(identity_row.verified_owner_id,applicant.verified_owner_id)
            WHERE h.status=#{status} ORDER BY h.id DESC LIMIT #{size} OFFSET #{offset}
            """)
    List<HousingApplication> reviewPage(@Param("reviewer") long reviewer, @Param("status") String status,
                                        @Param("size") int size, @Param("offset") int offset);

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
