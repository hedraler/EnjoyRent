package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.RentalUnitContext;

import org.apache.ibatis.annotations.*;

/** 推广业务所需房源上下文的数据访问接口，负责当前版本、房源行锁、账号及产权人关联查询。业务规则由上下文服务判断。 */
@Mapper
public interface PromotionContextMapper {

    /** 读取出租对象所属房源，调用方随后按房源粒度加锁。 */
    @Select("SELECT property_id FROM rental_unit WHERE id=#{unitId}")
    Long propertyId(long unitId);

    /** 锁定房源主记录，刷新本地缓存并统一跨业务锁顺序。 */
    @Select("SELECT id FROM rental_property WHERE id=#{propertyId} FOR UPDATE")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    Long lockProperty(long propertyId);

    /** 读取当前版本的房源和出租对象，不返回加锁前的会话缓存结果。 */
    @Select(
            """
            SELECT p.*, u.id unit_id, r.snapshot_json
            FROM rental_property p JOIN rental_unit u ON u.property_id=p.id
            JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            WHERE u.id=#{unitId}
            """)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    RentalUnitContext findUnit(long unitId);

    /** 统计当前出租对象的有效租赁。 */
    @Select("SELECT COUNT(*) FROM lease_intent WHERE unit_id=#{unitId} AND status='ACTIVE'")
    long activeLeases(long unitId);

    /** 检查账号是否关联同一已核实产权人。 */
    @Select(
            "SELECT COUNT(*) FROM owner_profile WHERE user_id=#{userId} AND"
                + " verified_owner_id=#{ownerId}")
    long sameOwner(@Param("userId") long userId, @Param("ownerId") long ownerId);

    /** 检查创作者账号当前是否启用。 */
    @Select("SELECT COUNT(*) FROM app_user WHERE id=#{userId} AND enabled=TRUE")
    long enabledUser(long userId);
}
