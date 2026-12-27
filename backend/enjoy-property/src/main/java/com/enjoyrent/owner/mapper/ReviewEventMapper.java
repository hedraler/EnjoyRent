package com.enjoyrent.owner.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.owner.model.ReviewEvent;
import org.apache.ibatis.annotations.Mapper;

/** 审核历史的数据访问接口，供业务服务新增决定并按对象查询历史。业务接口不提供修改或删除审核事件的能力。 */
@Mapper
public interface ReviewEventMapper extends BaseMapper<ReviewEvent> { }
