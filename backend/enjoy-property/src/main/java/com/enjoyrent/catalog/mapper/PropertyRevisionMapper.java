package com.enjoyrent.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.catalog.model.PropertyRevision;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 房源不可变内容版本的数据访问接口，为服务层新增快照及查询指定历史版本提供持久化能力。 */
@Mapper
public interface PropertyRevisionMapper extends BaseMapper<PropertyRevision> {
    /** 当前版本与产权申请的批量查询结果。只返回回避标志，不返回审核人的产权人编号。 */
    record Current(long propertyId, int revisionNumber, String snapshotJson, Long housingApplicationId,
                   Boolean reviewBlocked) {}

    /** 传入已通过角色与归属校验的当页房源。旧房源允许缺少后续版本才引入的住房申请。 */
    @Select("""
            <script>
            SELECT p.id AS property_id, p.revision_number, r.snapshot_json, h.housing_id AS housing_application_id,
                   (p.owner_user_id=#{reviewer} OR COALESCE(p.verified_owner_id=#{verified}, FALSE)) AS review_blocked
            FROM rental_property p
            JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
            LEFT JOIN housing_link h ON h.property_id=p.id
            WHERE p.id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<Current> currentPage(@Param("ids") List<Long> ids, @Param("reviewer") Long reviewer, @Param("verified") Long verified);
}
