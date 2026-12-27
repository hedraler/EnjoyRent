package com.enjoyrent.booking.service;

import com.enjoyrent.common.business.*;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class TradeFacts {
    public static final String REWARD_VERSION =
            "COALESCE((SELECT e.id FROM operation_event e WHERE e.subject_type='REWARD' AND e.subject_id=r.id"
            + " ORDER BY e.id DESC LIMIT 1),0) AS version ";
    private final BusinessStore db;
    private final OperationAudit audit;

    /** 使用本地业务锁确定并发顺序。只在房源服务作过可租裁决后才允许新增占用。 */
    public void lock(String kind,long id){
        int created=db.update((db.postgres()
                ? "INSERT INTO trade_guard(kind,subject) VALUES(?,?) ON CONFLICT(kind,subject) DO NOTHING"
                : "INSERT INTO trade_guard(kind,subject) VALUES(?,?) ON DUPLICATE KEY UPDATE subject=subject"),kind,id);
        // ON CONFLICT DO NOTHING does not hold the existing guard row for the caller.
        if(db.postgres() && created==0 && db.one(
                "SELECT subject FROM trade_guard WHERE kind=? AND subject=? FOR UPDATE",kind,id)==null)
            throw new IllegalStateException("交易并发控制记录丢失");
    }
    public void lockUnit(long id){lock("UNIT",id);}
    public boolean self(Row r,long user){
        return r.number("owner_user_id")==user ||
            db.count("SELECT COUNT(*) FROM trade_owner WHERE user_id=? AND verified_owner_id=?",user,r.number("verified_owner_id"))>0;
    }
    public void event(BusinessActor actor,String type,long id,String action,String detail){
        audit.audit(actor,type,id,action,detail);
    }
    public void systemEvent(String type,long id,String action,String detail){
        event(new BusinessActor(0,Set.of("SYSTEM")),type,id,action,detail);
    }
    public void release(String kind,long subject){
        db.update("""
            UPDATE inventory_link SET wanted='RELEASED',revision=revision+1,retry_at=CURRENT_TIMESTAMP(3)
            WHERE kind=? AND subject=? AND wanted='ACTIVE'
            """,kind,subject);
    }
    public void finishIntent(long intent){
        release("INTENT",intent);
        release("LEASE",intent);
    }
    public void bookingProtection(long booking){
        db.update((db.postgres() ? """
            UPDATE inventory_link l
            SET wanted=CASE WHEN b.status IN ('CANCELLED','EXPIRED','NO_SHOW') THEN 'RELEASED' ELSE 'ACTIVE' END,
                expires_at=CASE WHEN b.status='ARRIVED' THEN b.arrived_at+interval '7 day' ELSE NULL END,
                revision=l.revision+1,retry_at=statement_timestamp()
            FROM booking b WHERE l.subject=b.id AND l.kind='BOOK' AND l.subject=? AND l.wanted='ACTIVE'
            """ : """
            UPDATE inventory_link l JOIN booking b ON l.subject=b.id
            SET l.wanted=IF(b.status IN ('CANCELLED','EXPIRED','NO_SHOW'),'RELEASED','ACTIVE'),
                l.expires_at=CASE WHEN b.status='ARRIVED' THEN b.arrived_at+INTERVAL 7 DAY ELSE NULL END,
                l.revision=l.revision+1,l.retry_at=CURRENT_TIMESTAMP(3)
            WHERE l.kind='BOOK' AND l.subject=? AND l.wanted='ACTIVE'
            """),booking);
    }
    public void requireUnsettled(long reward){
        if(db.count("SELECT COUNT(*) FROM funds_job WHERE reward_id=? AND state<>'DONE'",reward)>0)
            throw BusinessRules.conflict("奖励已进入资金核对，请稍后查看结果");
    }
}
