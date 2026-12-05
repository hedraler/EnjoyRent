package com.enjoyrent.common.business;

import com.enjoyrent.common.security.BusinessActor;

/** 共用操作审计契约，为源业务事务追加审计并返回可供异步效果关联的主键。 */
public interface OperationAudit {
    /** 按实际操作者或显式系统身份登记一次业务事实。 */
    long audit(BusinessActor actor, String type, long id, String action, String detail);
}
