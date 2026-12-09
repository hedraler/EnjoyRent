package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.common.business.BusinessStore;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name="app.phase4.enabled",havingValue="true")
public class WorkspaceEvents {
    private final DomainOutbox outbox;
    private final BusinessStore db;

    public void audited(long audit,String subject,long id,String action) {
        String type=switch(subject) {
            case "BOOKING" -> "BookingChanged";
            case "INTENT", "CONTRACT", "RENT_BILL" -> "LeaseBillingChanged";
            case "REWARD" -> switch(action) {
                case "SETTLE" -> "RewardSettled";
                case "REVERSE" -> "RewardReversed";
                default -> null;
            };
            default -> null;
        };
        if(type!=null && !action.startsWith("MQ_"))
            outbox.record("workspace:audit:"+audit,type,subject,id,null,Map.of("auditId",audit),DomainOutbox.Channel.WORKSPACE,null);
    }

    @Bean
    @ConditionalOnProperty(name="app.phase4.owner-summary-enabled",havingValue="true",matchIfMissing=true)
    public RocketSubscription ownerSummarySubscription(@Value("${app.phase4.owner-summary-group:enjoy-rent-owner-summary-v1}") String group,
                                                       WorkspaceEvents service) {
        return outbox.subscription(DomainOutbox.Channel.WORKSPACE,"BookingChanged || LeaseBillingChanged",group,"OWNER_SUMMARY",service::owner);
    }

    @Bean
    @ConditionalOnProperty(name="app.phase4.creator-summary-enabled",havingValue="true",matchIfMissing=true)
    public RocketSubscription creatorSummarySubscription(@Value("${app.phase4.creator-summary-group:enjoy-rent-creator-summary-v1}") String group,
                                                         WorkspaceEvents service) {
        return outbox.subscription(DomainOutbox.Channel.WORKSPACE,"RewardSettled || RewardReversed",group,"CREATOR_SUMMARY",service::creator);
    }

    private boolean claim(String group,String event) {
        return db.update("INSERT IGNORE INTO workspace_event_receipt(consumer,event_key) VALUES(?,?)",group,event)==1;
    }

    // Serialize replacement against the same source row used by writers, then read its current absolute value.
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public boolean owner(DomainOutbox.Fact fact) {
        if(!claim("OWNER",fact.key())) return true;
        long id=fact.id();
        if("BOOKING".equals(fact.aggregateType())) {
            var row=db.one("SELECT owner_user_id,status,version FROM booking WHERE id=? FOR UPDATE",id);
            db.update("""
                    INSERT INTO owner_booking_summary(booking_id,owner_user_id,status,version) VALUES(?,?,?,?)
                    ON DUPLICATE KEY UPDATE status=VALUES(status),version=VALUES(version)
                    """,id,row.number("owner_user_id"),row.text("status"),row.number("version"));
            return true;
        }
        var contract=switch(fact.aggregateType()) {
            case "INTENT" -> db.one("SELECT id FROM lease_contract WHERE intent_id=?",id);
            case "RENT_BILL" -> db.one("SELECT contract_id id FROM rent_bill WHERE id=?",id);
            case "CONTRACT" -> db.one("SELECT id FROM lease_contract WHERE id=?",id);
            default -> throw new IllegalArgumentException("未知账单事件");
        };
        if(contract==null) return true; // Offline intents have no contract.
        long contractId=contract.number("id");
        var source=db.one("SELECT owner_user_id,status FROM lease_contract WHERE id=? FOR UPDATE",contractId);
        var bills=db.one("""
                SELECT COUNT(*) total,COALESCE(SUM(amount_fen),0) amount FROM rent_bill
                WHERE contract_id=? AND status='PENDING' AND ? IN ('ACTIVE','ENDED')
                """,contractId,source.text("status"));
        db.update("""
                INSERT INTO owner_contract_summary(contract_id,owner_user_id,pending_bills,pending_fen) VALUES(?,?,?,?)
                ON DUPLICATE KEY UPDATE pending_bills=VALUES(pending_bills),pending_fen=VALUES(pending_fen)
                """,contractId,source.number("owner_user_id"),bills.number("total"),bills.number("amount"));
        return true;
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public boolean creator(DomainOutbox.Fact fact) {
        if(!claim("CREATOR",fact.key())) return true;
        var reward=db.one("SELECT creator_user_id,status,net_fen FROM reward_claim WHERE id=? FOR UPDATE",fact.id());
        boolean settled="SETTLED".equals(reward.text("status"))
                && db.count("SELECT COUNT(*) FROM reward_reversal WHERE reward_id=?",fact.id())==0;
        db.update("""
                INSERT INTO creator_reward_summary(reward_id,creator_user_id,net_fen) VALUES(?,?,?)
                ON DUPLICATE KEY UPDATE net_fen=VALUES(net_fen)
                """,fact.id(),reward.number("creator_user_id"),settled ? reward.number("net_fen") : 0);
        return true;
    }
}
