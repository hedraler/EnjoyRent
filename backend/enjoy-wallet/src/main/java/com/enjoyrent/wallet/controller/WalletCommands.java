package com.enjoyrent.wallet.controller;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Funds.*;
import com.enjoyrent.wallet.dto.WalletContracts.Purpose;
import com.enjoyrent.wallet.service.MemberStatus;
import com.enjoyrent.wallet.service.WalletLedgerService;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

import static com.enjoyrent.common.business.BusinessRules.*;

/** 幂等回执与分录同事务。取消预留与预留争用同一主键，先到的取消也有记录。 */
@RestController
@RequestMapping("/internal/wallet")
@RequiredArgsConstructor
public class WalletCommands {
    private final BusinessStore db;
    private final TransactionTemplate tx;
    private final MemberStatus members;
    private final WalletLedgerService ledger;

    private byte[] fingerprint(Command c){
        try {
            return MessageDigest.getInstance("SHA-256").digest(String.join("|",c.key(),c.action().name(),
                    Long.toString(c.owner()),Long.toString(c.creator()),Long.toString(c.reservation()),
                    Objects.toString(c.purpose(),""),Long.toString(c.amount()),Long.toString(c.fee()))
                    .getBytes(StandardCharsets.UTF_8));
        } catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private void validate(Command c){
        InternalClient.require("trade");
        if(c.key()==null || !c.key().matches("[A-Za-z0-9_-]{1,80}") || c.owner()<=0 || c.action()==null)
            throw bad("无效资金指令");
        switch(c.action()){
            case RESERVE -> {
                if(!("ARRIVAL_REWARD".equals(c.purpose()) || "DEAL_REWARD".equals(c.purpose())) ||
                   c.reservation()!=0 || c.amount()<=0 || c.creator()!=0 || c.fee()!=0)throw bad("预留条件无效");
            }
            case RELEASE -> {
                if(c.reservation()<=0 || !c.key().equals("RELEASE_"+c.reservation()))throw bad("释放编号无效");
            }
            case SETTLE,REVERSE -> {
                String prefix=c.action()==Action.SETTLE?"REWARD_":"REVERSE_";
                if(!c.key().matches(prefix+"[1-9][0-9]*") || c.creator()<=0 || c.reservation()<=0 ||
                   c.amount()<=0 || c.fee()!=fee(c.amount()))throw bad("结算信息无效");
            }
        }
    }
    private Receipt find(Command c,boolean lock){
        var row=db.one("SELECT * FROM wallet_command WHERE operation_id=?"+(lock?" FOR UPDATE":""),c.key());
        if(row==null)return null;
        if(!MessageDigest.isEqual((byte[])row.values().get("fingerprint"),fingerprint(c)))throw conflict("同一资金编号的请求条件不同");
        return new Receipt(c.key(),row.text("state"),row.nullable("reservation_id"));
    }
    @PostMapping("/status")
    public Receipt status(@RequestBody Command c){
        validate(c);
        var got=find(c,false);
        return got!=null?got:new Receipt(c.key(),"UNKNOWN",null);
    }
    @PostMapping("/execute")
    public Receipt execute(@RequestBody Command c){
        Receipt prior=status(c);
        if(!prior.state().equals("UNKNOWN"))return prior;
        if(c.action()==Action.RESERVE || c.action()==Action.SETTLE)members.requireEnabled(c.owner());
        if(c.action()==Action.SETTLE)members.requireEnabled(c.creator());
        return tx.execute(t->apply(c,false));
    }
    @PostMapping("/cancel")
    public Receipt cancel(@RequestBody Command c){
        validate(c);
        if(c.action()!=Action.RESERVE)throw bad("仅能撤销未确认的预留");
        return tx.execute(t->apply(c,true));
    }
    private Receipt apply(Command c,boolean cancel){
        db.update((db.postgres() ? """
            INSERT INTO wallet_command(operation_id,action,fingerprint,state) VALUES(?,?,?,'PENDING')
            ON CONFLICT(operation_id) DO NOTHING
            """ : """
            INSERT INTO wallet_command(operation_id,action,fingerprint,state) VALUES(?,?,?,'PENDING')
            ON DUPLICATE KEY UPDATE operation_id=operation_id
            """),c.key(),c.action().name(),fingerprint(c));
        var prior=find(c,true);
        if("CANCELLED".equals(prior.state()) || (!cancel && "DONE".equals(prior.state())))return prior;
        Long ref=prior.reservation();
        if(cancel){
            if(ref!=null)ledger.release(c.owner(),ref,"交易未完成，撤销本次预算预留");
        }else{
            ref=switch(c.action()){
                case RESERVE -> ledger.reserve(c.owner(),Purpose.valueOf(c.purpose()),c.key(),c.amount()).id();
                case RELEASE -> ledger.release(c.owner(),c.reservation(),"奖励已终止，解除对应预算").id();
                case SETTLE -> {
                    ledger.settle(c.owner(),c.creator(),c.reservation(),c.amount(),c.fee(),c.key());
                    yield c.reservation();
                }
                case REVERSE -> {
                    verifyOriginal(c);
                    ledger.reverseReward(c.owner(),c.creator(),c.amount(),c.fee(),c.key());
                    yield c.reservation();
                }
            };
        }
        String state=cancel?"CANCELLED":"DONE";
        db.update("UPDATE wallet_command SET state=?,reservation_id=? WHERE operation_id=?",state,ref,c.key());
        return new Receipt(c.key(),state,ref);
    }
    private void verifyOriginal(Command c){
        String key="REWARD_"+c.key().substring("REVERSE_".length());
        if(db.count("""
            SELECT COUNT(*) FROM wallet_reservation r JOIN wallet_account a ON a.id=r.account_id
            JOIN wallet_transaction t ON t.operation_key=CONCAT(r.settlement_key,'_NET') AND t.account_id=a.id
            JOIN wallet_entry e ON e.transaction_id=t.id AND e.delta_fen>0 JOIN wallet_account b ON b.id=e.account_id
            WHERE r.id=? AND a.owner_user_id=? AND r.status='SETTLED' AND r.amount_fen=? AND r.settlement_key=?
              AND b.owner_user_id=? AND e.delta_fen=?
            """,c.reservation(),c.owner(),c.amount(),key,c.creator(),c.amount()-c.fee())!=1)
            throw conflict("原奖励入账不匹配");
    }

    /** 同一账户内部的可用、冻结两条腿合为一条变化。按交易分页确保不会拆散收付款。 */
    @PostMapping("/postings")
    public List<Posting> postings(@RequestBody Display.Page page){
        InternalClient.require("trade");
        if(page.after()<0 || page.limit()<1 || page.limit()>250)throw bad("流水分页无效");
        return db.list("""
            SELECT t.id,t.created_at,t.kind,t.business_type,t.business_key,a.owner_user_id,
              SUM(CASE WHEN e.bucket='AVAILABLE' THEN e.delta_fen ELSE 0 END) av,SUM(CASE WHEN e.bucket='FROZEN' THEN e.delta_fen ELSE 0 END) fr
            FROM (SELECT * FROM wallet_transaction WHERE id>? ORDER BY id LIMIT ?) t
            JOIN wallet_entry e ON e.transaction_id=t.id JOIN wallet_account a ON a.id=e.account_id
            WHERE a.owner_user_id IS NOT NULL
            GROUP BY t.id,t.created_at,t.kind,t.business_type,t.business_key,a.owner_user_id
            ORDER BY t.id,a.owner_user_id
            """,page.after(),page.limit()).stream().map(r->new Posting(r.number("id"),r.number("owner_user_id"),
                    r.text("kind"),r.text("business_type"),r.text("business_key"),r.number("av"),r.number("fr"),
                    r.time("created_at"))).toList();
    }
}
