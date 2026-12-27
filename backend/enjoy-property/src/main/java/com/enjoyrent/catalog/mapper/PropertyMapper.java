package com.enjoyrent.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.catalog.model.RentalProperty;
import org.apache.ibatis.annotations.*;

/** 房源主表的数据访问接口，提供归属记录持久化、状态行锁和单条公开快照。列表查询归搜索服务。 */
@Mapper
public interface PropertyMapper extends BaseMapper<RentalProperty> {
    /** 表示主表的当前发布状态与对应版本内容。仅可见房源带有完整快照，对外返回前须提取公开字段。 */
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

    /** 按房源编号读取主表版本，下架的房源仍有版本，编号不存在才返回空。 */
    @Select("SELECT version FROM rental_property WHERE id=#{id}")
    Long currentVersion(long id);
    /** 分配第一个自增 ID 前，在同一写事务中取得共享锁；批量写入也只需锁一次。 */
    @Select("SELECT resource_name FROM maintenance_gate WHERE resource_name='rental_property' FOR SHARE")
    String lockIdAllocation();

    /** 检查结构或地址变更是否会影响有效预约和租赁，调用方已持房源行锁。 */
    @Select("SELECT COUNT(*) FROM unit_decision WHERE property_id=#{id} AND phase<>'RELEASED' AND (expires_at IS NULL OR expires_at>CURRENT_TIMESTAMP(3))")
    long protectedUses(long id);
    /** 锁定房源状态，在同一事务内检查版本并变更。 */
    @Select("SELECT * FROM rental_property WHERE id=#{id} FOR UPDATE")
    RentalProperty lock(long id);
}
