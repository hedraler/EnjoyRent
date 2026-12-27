package com.enjoyrent.common.business;

import com.enjoyrent.common.security.BusinessActor;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
public class LocalAudit implements OperationAudit {
    public record Recorded(long number, String type, long id, String action) {}
    private final BusinessStore db;
    private final ApplicationEventPublisher events;
    @Override
    @Transactional(propagation=Propagation.MANDATORY)
    public long audit(BusinessActor actor,String type,long id,String action,String detail){
        boolean system=actor.userId()==0 && actor.roles().equals(Set.of("SYSTEM"));
        if(actor.userId()<=0 && !system)throw BusinessRules.forbidden();
        long key=db.insert("""
            INSERT INTO operation_event(actor_user_id,actor_kind,subject_type,subject_id,action,detail)
            VALUES(?,?,?,?,?,?)
            """,system?null:actor.userId(),system?"SYSTEM":"USER",type,id,action,detail==null?"":detail);
        events.publishEvent(new Recorded(key,type,id,action));
        return key;
    }
}
