package com.enjoyrent.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.catalog.model.PropertyRevision;
import org.apache.ibatis.annotations.Mapper;

/** 房源不可变内容版本的数据访问接口，为服务层新增快照及查询指定历史版本提供持久化能力。 */
@Mapper
public interface PropertyRevisionMapper extends BaseMapper<PropertyRevision> { }
