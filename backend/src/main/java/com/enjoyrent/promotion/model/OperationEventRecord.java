package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 操作审计的持久化记录，保存实际操作主体、业务对象及动作说明。系统操作使用独立主体种类，插入后取得事件主键。 */
@Getter
@Setter
public class OperationEventRecord {
    private Long id;
    private Long actorUserId;
    private Long subjectId;
    private String actorKind;
    private String subjectType;
    private String action;
    private String detail;
}
