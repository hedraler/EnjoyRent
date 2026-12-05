package com.enjoyrent.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.catalog.model.RentalProperty;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 房源主表的数据访问接口，提供归属记录持久化、状态行锁和公开列表查询。公开查询只包含当前已批准且上架的版本，筛选值全部参数化绑定。 */
@Mapper
public interface PropertyMapper extends BaseMapper<RentalProperty> {
    record PublicationSnapshot(long id, long ownerUserId, long version, int revisionNumber,
                               boolean visible, java.time.Instant updatedAt, String snapshotJson) { }

    /** 同一条主库查询同时取得行版本和所指向的内容；下架时只返回状态和版本。 */
    @Select("""
            SELECT p.id, p.owner_user_id, p.version, p.revision_number,
                   p.status='APPROVED' AND p.published AS visible, p.updated_at, r.snapshot_json
            FROM rental_property p LEFT JOIN property_revision r
              ON p.status='APPROVED' AND p.published AND r.property_id=p.id AND r.revision_number=p.revision_number
            WHERE p.id=#{id}
            """)
    PublicationSnapshot currentPublication(long id);

    @Select("SELECT version FROM rental_property WHERE id=#{id}")
    Long currentVersion(long id);
    /** 分配第一个自增 ID 前，在同一写事务中取得共享锁；批量写入也只需锁一次。 */
    @Select("SELECT resource_name FROM maintenance_gate WHERE resource_name='rental_property' FOR SHARE")
    String lockIdAllocation();

    /** 检查结构或地址变更是否会影响有效预约和租赁，调用方已持房源行锁。 */
    @Select("SELECT (SELECT COUNT(*) FROM booking WHERE property_id=#{id} AND (status IN ('REQUESTED','ACCEPTED','PAID','REVIEW') OR (status='ARRIVED' AND arrived_at>UTC_TIMESTAMP(3)-INTERVAL 7 DAY))) + (SELECT COUNT(*) FROM lease_intent i JOIN rental_unit u ON u.id=i.unit_id WHERE u.property_id=#{id} AND i.status IN ('DRAFT','REVIEW','DISPUTED','ACTIVE'))")
    long protectedUses(long id);
    String PUBLIC_FILTER = " FROM rental_property p JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number "
            + "WHERE p.published=TRUE AND p.status='APPROVED' "
            + "AND (#{city}='' OR JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.input.city'))=#{city}) "
            + "AND (#{mode}='' OR p.rental_mode=#{mode}) "
            + "AND (#{q}='' OR LOCATE(#{q},JSON_UNQUOTE(JSON_EXTRACT(r.snapshot_json,'$.input.title')))>0) ";

    /** 锁定房源状态，在同一事务内检查版本并变更。 */
    @Select("SELECT * FROM rental_property WHERE id=#{id} FOR UPDATE")
    RentalProperty lock(long id);

    /** 按城市、出租模式和标题关键词分页读取公开房源。 */
    @Select("SELECT p.*" + PUBLIC_FILTER + "ORDER BY p.id DESC LIMIT #{size} OFFSET #{offset}")
    List<RentalProperty> published(@Param("city") String city, @Param("mode") String mode,
            @Param("q") String q, @Param("size") int size, @Param("offset") int offset);

    /** 使用与公开列表相同的条件计算总数。 */
    @Select("SELECT COUNT(*)" + PUBLIC_FILTER)
    long publishedCount(@Param("city") String city, @Param("mode") String mode, @Param("q") String q);
}
