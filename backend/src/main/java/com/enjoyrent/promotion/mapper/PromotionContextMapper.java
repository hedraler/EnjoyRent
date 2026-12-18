package com.enjoyrent.promotion.mapper;

import com.enjoyrent.promotion.model.PromotionCardRecord;
import com.enjoyrent.promotion.model.RentalUnitContext;
import java.util.List;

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

    /** 仅为已分页的合作一次读取当前房源、租赁和产权关系。缺少当前版本时仍保留原合作与单元编号。 */
    @Select("""
            <script>
            SELECT c.id cooperation_id, c.unit_id, c.creator_user_id, c.status cooperation_status, c.expires_at,
                   p.id, p.owner_user_id, p.verified_owner_id, p.status, p.published, p.rental_mode, r.snapshot_json,
                   o.username owner_username, a.enabled creator_enabled,
                   EXISTS (SELECT 1 FROM lease_intent l WHERE l.unit_id=c.unit_id AND l.status='ACTIVE') rented,
                   EXISTS (SELECT 1 FROM owner_profile f WHERE f.user_id=c.creator_user_id
                             AND f.verified_owner_id=p.verified_owner_id) related_owner
            FROM cooperation c
            JOIN app_user a ON a.id=c.creator_user_id
            LEFT JOIN rental_unit u ON u.id=c.unit_id
            LEFT JOIN rental_property p ON p.id=u.property_id
            LEFT JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            LEFT JOIN app_user o ON o.id=p.owner_user_id
            WHERE c.id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<PromotionCardRecord> cards(@Param("ids") List<Long> ids);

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
