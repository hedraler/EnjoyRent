package com.enjoyrent.promotion.service;

import static com.enjoyrent.common.business.BusinessRules.forbidden;

import com.enjoyrent.common.business.OperationAudit;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.mapper.PromotionEventMapper;
import com.enjoyrent.promotion.model.OperationEventRecord;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 共用审计写入契约的 MyBatis 实现，校验操作身份并将带主键的审计交给源业务关联。 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class PromotionAuditWriter implements OperationAudit {
    private final PromotionEventMapper mapper;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.enjoyrent.infrastructure.messaging.WorkspaceEvents workspace;

    /** 在当前事务内追加一次用户或系统操作，返回数据库生成的原始审计编号。 */
    @Override
    public long audit(BusinessActor actor, String type, long id, String action, String detail) {
        boolean system = actor.userId() == 0 && actor.roles().equals(Set.of("SYSTEM"));
        if (actor.userId() <= 0 && !system) {
            throw forbidden();
        }
        OperationEventRecord record = new OperationEventRecord();
        record.setActorUserId(system ? null : actor.userId());
        record.setActorKind(system ? "SYSTEM" : "USER");
        record.setSubjectType(type);
        record.setSubjectId(id);
        record.setAction(action);
        record.setDetail(detail);
        mapper.insert(record);
        if (workspace!=null) workspace.audited(record.getId(),type,id,action);
        return record.getId();
    }
}
