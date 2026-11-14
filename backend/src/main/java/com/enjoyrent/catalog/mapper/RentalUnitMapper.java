package com.enjoyrent.catalog.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.catalog.model.RentalUnit;
import org.apache.ibatis.annotations.Mapper;

/** 出租对象标识的数据访问接口，按房源和编码创建或查询稳定ID。历史对象不删除，是否属于当前房源内容由当前版本快照确定。 */
@Mapper
public interface RentalUnitMapper extends BaseMapper<RentalUnit> { }
