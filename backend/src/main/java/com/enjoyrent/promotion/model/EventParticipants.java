package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 业务事件参与人的查询结果，用于确定同事务站内通知接收者。业务服务负责去重并排除操作人。 */
@Getter
@Setter
public class EventParticipants {
    private Long firstUser;
    private Long secondUser;
}
