package com.enjoyrent.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.catalog.model.RentalProperty;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 房源主表的数据访问接口，提供归属记录持久化、状态行锁和公开列表查询。公开查询只包含当前已批准且上架的版本，筛选值全部参数化绑定。 */
@Mapper
public interface PropertyMapper extends BaseMapper<RentalProperty> {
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
