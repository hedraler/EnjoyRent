package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.business.*;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.bad;

/** 本库汇总和原业务事实一次提交。跨服务仅广播奖励号与终态版本。 */
@RestController
@RequiredArgsConstructor
public class WorkspaceChanges {
    private final DomainOutbox outbox;
    private final BusinessStore db;

    @EventListener
    @Transactional(propagation=Propagation.MANDATORY)
    public void changed(LocalAudit.Recorded fact) {
        long id=fact.id();
        if(fact.action().startsWith("MQ_"))return;
        if(fact.type().equals("REWARD")){
            if(Set.of("SETTLE","REVERSE").contains(fact.action()))
                outbox.change("CreatorRevenueChanged","REWARD",id,fact.action().equals("SETTLE")?1L:2L,Map.of("id",id));
            return;
        }
        if(fact.type().equals("BOOKING")){
            db.update((db.postgres() ? """
                INSERT INTO owner_booking_summary(booking_id,owner_user_id,status,version)
                SELECT id,owner_user_id,status,version FROM booking WHERE id=?
                ON CONFLICT(booking_id) DO UPDATE SET status=EXCLUDED.status,version=EXCLUDED.version WHERE EXCLUDED.version>=owner_booking_summary.version
                """ : """
                INSERT INTO owner_booking_summary(booking_id,owner_user_id,status,version)
                SELECT id,owner_user_id,status,version FROM booking WHERE id=?
                ON DUPLICATE KEY UPDATE status=VALUES(status),version=VALUES(version)
                """),id);
            return;
        }
        String predicate=switch(fact.type()){
            case "CONTRACT" -> "c.id=?";
            case "INTENT" -> "c.intent_id=?";
            case "RENT_BILL" -> "c.id=(SELECT contract_id FROM rent_bill WHERE id=?)";
            default -> null;
        };
        if(predicate==null)return;
        db.update((db.postgres() ? """
            INSERT INTO owner_contract_summary(contract_id,owner_user_id,pending_bills,pending_fen)
            SELECT c.id,c.owner_user_id,COUNT(b.id),COALESCE(SUM(b.amount_fen),0)
            FROM lease_contract c LEFT JOIN rent_bill b ON c.id=b.contract_id
              AND b.status='PENDING' AND c.status IN ('ACTIVE','ENDED')
            WHERE %s GROUP BY c.id,c.owner_user_id
            ON CONFLICT(contract_id) DO UPDATE SET pending_bills=EXCLUDED.pending_bills,pending_fen=EXCLUDED.pending_fen
            """ : """
            INSERT INTO owner_contract_summary(contract_id,owner_user_id,pending_bills,pending_fen)
            SELECT c.id,c.owner_user_id,COUNT(b.id),COALESCE(SUM(b.amount_fen),0)
            FROM lease_contract c LEFT JOIN rent_bill b ON c.id=b.contract_id
              AND b.status='PENDING' AND c.status IN ('ACTIVE','ENDED')
            WHERE %s GROUP BY c.id,c.owner_user_id
            ON DUPLICATE KEY UPDATE pending_bills=VALUES(pending_bills),pending_fen=VALUES(pending_fen)
            """).formatted(predicate),id);
    }

    @PostMapping("/internal/workspace/revenue")
    public List<Workspace.Revenue> revenue(@RequestBody Display.Page page){
        InternalClient.require("promotion");
        if(page.limit()<1 || page.limit()>250 || page.after()<0)throw bad("分页参数错误");
        return db.list("""
            SELECT r.id,r.creator_user_id,r.net_fen,v.reward_id reversed_id FROM reward_claim r
            LEFT JOIN reward_reversal v ON r.id=v.reward_id
            WHERE r.status='SETTLED' AND r.id>? ORDER BY r.id LIMIT ?
            """,page.after(),page.limit()).stream().map(r->{
                boolean reversed=r.nullable("reversed_id")!=null;
                return new Workspace.Revenue(r.number("id"),r.number("creator_user_id"),
                        reversed?0:r.number("net_fen"),reversed?2:1);
            }).toList();
    }
}
