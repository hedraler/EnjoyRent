package com.enjoyrent.statement;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.transport.*;
import java.sql.Timestamp;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;

/** 按实际收付款方构建。抵租和赔付在租客侧是用途说明，房东侧是托管转入。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PersonalEntries implements FactHandler {
    private final BusinessStore db;
    private final TransactionTemplate tx;
    private final InternalClient rpc;
    private static final String DUPLICATE=" ON DUPLICATE KEY UPDATE id=personal_entry.id";
    private static final String DUPLICATE_PG=" ON CONFLICT(origin,ref_id,user_id,kind) DO NOTHING";
    private volatile boolean initialized;

    @Transactional(propagation=Propagation.MANDATORY)
    public void deposit(long id){
        db.update("""
            INSERT INTO personal_entry(user_id,origin,ref_id,kind,ref_key,happened_at,amount_fen,booking_id,gross_fen)
            SELECT CASE WHEN side.tenant=1 THEN b.tenant_user_id ELSE b.owner_user_id END,'DEPOSIT',d.id,d.kind,d.operation_key,d.created_at,
                CASE WHEN d.kind='PAY' THEN -d.amount_fen WHEN d.kind='REFUND' OR side.tenant=0 THEN d.amount_fen ELSE 0 END,
                b.id,d.amount_fen
            FROM deposit_transaction d JOIN booking b ON b.id=d.booking_id
            CROSS JOIN (SELECT 1 tenant UNION ALL SELECT 0) side
            WHERE (side.tenant=1 OR d.kind IN ('RENT_CREDIT','COMPENSATE')) AND (?=0 OR d.id=?)
            """+(db.postgres() ? DUPLICATE_PG : DUPLICATE),id,id);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void rent(long id){
        db.update("""
            INSERT INTO personal_entry(user_id,origin,ref_id,kind,ref_key,happened_at,amount_fen,
                booking_id,contract_id,bill_id,gross_fen,credit_fen,discount_fen,coupon_id)
            SELECT CASE WHEN side.tenant=1 THEN p.tenant_user_id ELSE p.owner_user_id END,'RENT',p.id,'RENT_PAYMENT',CONCAT('RENT_',p.id),
                p.created_at,CASE WHEN side.tenant=1 THEN -p.paid_fen ELSE p.paid_fen END,i.booking_id,c.id,b.id,p.amount_fen,p.credit_fen,
                p.coupon_discount_fen,CASE WHEN side.tenant=1 THEN p.coupon_id ELSE NULL END
            FROM rent_payment p JOIN rent_bill b ON b.id=p.bill_id JOIN lease_contract c ON c.id=b.contract_id
            JOIN lease_intent i ON i.id=c.intent_id CROSS JOIN (SELECT 1 tenant UNION ALL SELECT 0) side
            WHERE ?=0 OR p.id=?
            """+(db.postgres() ? DUPLICATE_PG : DUPLICATE),id,id);
    }

    private void wallet(Funds.Posting p){
        long net=Math.addExact(p.availableDelta(),p.frozenDelta());
        String original=p.kind().equals("REVERSAL")?p.businessKey().replaceFirst("^REVERSE_","REWARD_"):null;
        db.update("""
            INSERT INTO personal_entry(user_id,origin,ref_id,kind,ref_key,original_key,happened_at,
                amount_fen,available_delta,frozen_delta)
            VALUES(?,'WALLET',?,?,?,?,?,?,?,?)
            """+(db.postgres() ? DUPLICATE_PG : DUPLICATE),p.user(),p.id(),p.kind(),p.businessKey(),original,Timestamp.from(p.at()),net,
                p.availableDelta(),p.frozenDelta());
    }
    private Funds.Posting[] page(long after,int limit){
        return rpc.call("wallet","/internal/wallet/postings",new Display.Page(after,limit),Funds.Posting[].class);
    }
    public boolean accepts(String source,String type){
        return "wallet".equals(source) && "WalletPosted".equals(type);
    }
    public Runnable prepare(DomainOutbox.Fact fact){
        var batch=page(fact.id()-1,1);
        if(batch.length==0 || Arrays.stream(batch).anyMatch(r->r.id()!=fact.id()))
            throw new IllegalStateException("原始钱包流水未就绪");
        return ()->Arrays.stream(batch).forEach(this::wallet);
    }
    public void apply(DomainOutbox.Fact fact){throw new IllegalStateException("需在事务外读取钱包分录");}

    public void replay(){
        tx.executeWithoutResult(t->{
            deposit(0);
            rent(0);
            db.update("UPDATE wallet_backfill SET complete=FALSE,through_id=0 WHERE singleton=1");
        });
        initialized=false;
        catchUp();
    }

    @Scheduled(initialDelay=500,fixedDelay=12000)
    public synchronized void catchUp(){
        if(initialized)return;
        try{
            tx.executeWithoutResult(t->{deposit(0);rent(0);});
            long after=db.count("SELECT through_id FROM wallet_backfill WHERE singleton=1");
            for(int round=0;round<50;round++){
                var batch=page(after,200);
                long last=Arrays.stream(batch).mapToLong(Funds.Posting::id).max().orElse(after);
                boolean end=Arrays.stream(batch).map(Funds.Posting::id).distinct().count()<200;
                tx.executeWithoutResult(t->{
                    Arrays.stream(batch).forEach(this::wallet);
                    db.update("UPDATE wallet_backfill SET through_id=GREATEST(through_id,?),complete=? WHERE singleton=1",last,end);
                });
                if(end){initialized=true;return;}
                after=last;
            }
        }catch(RuntimeException e){log.warn("个人流水回填待续 {}",e.getClass().getSimpleName());}
    }
}
