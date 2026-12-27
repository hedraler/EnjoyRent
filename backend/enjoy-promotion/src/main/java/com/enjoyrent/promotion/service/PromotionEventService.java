package com.enjoyrent.promotion.service;

import com.enjoyrent.common.business.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.transport.NoticeDelivery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service @RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class PromotionEventService {
    private final OperationAudit audit;
    private final BusinessStore db;
    private final DomainOutbox outbox;
    public void event(BusinessActor actor,String type,long id,String action,String detail) {
        long event=audit.audit(actor,type,id,action,detail);
        if(!type.equals("COOPERATION"))return;
        var c=db.one("SELECT owner_user_id,creator_user_id FROM cooperation WHERE id=?",id);
        for(String role:java.util.List.of("OWNER","CREATOR")){
            long recipient=c.number(role.equals("OWNER")?"owner_user_id":"creator_user_id");
            if(recipient!=actor.userId())outbox.change("NoticeRequested","NOTICE",event,recipient,
                   new NoticeDelivery(recipient,event,type,id,action,role,"推广合作有新进度",null,null,null));
        }
    }
    public void systemEvent(String type,long id,String action,String detail){
        event(new BusinessActor(0,java.util.Set.of("SYSTEM")),type,id,action,detail);
    }
}
