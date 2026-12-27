package com.enjoyrent.booking.service;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.Funds.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 交易侧资金待办。已提交的待办在本地成为排他裁决点，先查原号再决定是否发送。 */
@Service @RequiredArgsConstructor @Slf4j
public class FundsJobs {
    private final BusinessStore db;
    private final TradeFacts audit;
    private final ObjectMapper json;
    private final TradeReservations work;
    private final TradeDrill drill;

    @Transactional(propagation=Propagation.MANDATORY)
    public void release(long owner,long reservation,String reason){
        insert(Command.release(owner,reservation),null,null,reason);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void queue(Row reward,boolean reverse,Long reviewer,String reason){
        long id=reward.number("id");
        insert(new Command((reverse?"REVERSE_":"REWARD_")+id,reverse?Action.REVERSE:Action.SETTLE,
                reward.number("owner_user_id"),reward.number("creator_user_id"),reward.number("reservation_id"),
                null,reward.number("gross_fen"),reward.number("fee_fen")),id,reviewer,reason);
    }
    private void insert(Command command,Long reward,Long reviewer,String reason){
        db.update((db.postgres() ? """
            INSERT INTO funds_job(operation_id,command_json,reward_id,reviewer_id,reason) VALUES(?,?,?,?,?)
            ON CONFLICT(operation_id) DO NOTHING
            """ : """
            INSERT INTO funds_job(operation_id,command_json,reward_id,reviewer_id,reason) VALUES(?,?,?,?,?)
            ON DUPLICATE KEY UPDATE operation_id=operation_id
            """),command.key(),json.writeValueAsString(command),reward,reviewer,reason);
        var prior=db.one("SELECT command_json,reviewer_id FROM funds_job WHERE operation_id=?",command.key());
        if(!command.equals(json.readValue(prior.text("command_json"),Command.class))
                || !Objects.equals(reviewer,prior.nullable("reviewer_id")))throw conflict("资金裁决条件已变更");
    }

    @Scheduled(initialDelay=1200,fixedDelay=500)
    public void retry(){
        for(var r:db.list("""
            SELECT operation_id FROM funds_job WHERE state='PENDING' AND next_at<=CURRENT_TIMESTAMP(3)
            ORDER BY next_at LIMIT 24
            """)){
            try{deliver(r.text("operation_id"));}
            catch(RuntimeException e){log.warn("wallet_retry operation={} reason={}",r.text("operation_id"),e.getClass().getSimpleName());}
        }
    }
    public void deliver(String key){
        var plan=db.one("SELECT command_json FROM funds_job WHERE operation_id=? AND state='PENDING'",key);
        if(plan==null)return;
        Command cmd=json.readValue(plan.text("command_json"),Command.class);
        try{
            var receipt=work.wallet("status",cmd);
            if("UNKNOWN".equals(receipt.state())){
                receipt=work.wallet("execute",cmd);
                drill.checkpoint("lost-post-reply");
            }
            if(!"DONE".equals(receipt.state()) || !Objects.equals(cmd.reservation(),receipt.reservation()))
                throw conflict("资金回执需人工核查");
            work.transaction(()->{complete(cmd);return true;});
        }catch(RuntimeException failure){
            boolean reject=failure instanceof ResponseStatusException e && e.getStatusCode().is4xxClientError();
            work.transaction(()->db.update((db.postgres() ? """
                UPDATE funds_job SET state=CASE WHEN ? OR tries>=12 THEN 'REVIEW' ELSE 'PENDING' END,
                  next_at=statement_timestamp()+LEAST(120,2+tries*4)*interval '1 second',tries=tries+1
                WHERE operation_id=? AND state='PENDING'
                """ : """
                UPDATE funds_job SET state=CASE WHEN ? OR tries>=12 THEN 'REVIEW' ELSE 'PENDING' END,
                  next_at=TIMESTAMPADD(SECOND,LEAST(120,2+tries*4),CURRENT_TIMESTAMP(3)),tries=tries+1
                WHERE operation_id=? AND state='PENDING'
                """),reject,key));
            throw failure;
        }
    }
    private void complete(Command cmd){
        var pending=db.one("SELECT reward_id FROM funds_job WHERE operation_id=?",cmd.key());
        Long reward=pending.nullable("reward_id");
        if(reward!=null)db.one("SELECT id FROM reward_claim WHERE id=? FOR UPDATE",reward);
        var job=db.one("SELECT * FROM funds_job WHERE operation_id=? FOR UPDATE",cmd.key());
        if("DONE".equals(job.text("state")))return;
        if(cmd.action()==Action.SETTLE){
            if(db.update("""
                UPDATE reward_claim SET status='SETTLED',settled_at=CURRENT_TIMESTAMP(3)
                WHERE id=? AND reservation_id=? AND status='WAITING'
                """,reward,cmd.reservation())!=1)throw conflict("奖励状态需核查");
            audit.systemEvent("REWARD",reward,"SETTLE","异议期结束，已模拟结算");
        }else if(cmd.action()==Action.REVERSE){
            long reviewer=job.number("reviewer_id");
            db.update("INSERT INTO reward_reversal(reward_id,reviewer_user_id,reason) VALUES(?,?,?)",
                    reward,reviewer,job.text("reason"));
            audit.event(new BusinessActor(reviewer,Set.of("ROLE_ADMIN")),"REWARD",reward,"REVERSE",job.text("reason"));
        }
        db.update("UPDATE funds_job SET state='DONE' WHERE operation_id=?",cmd.key());
    }
}
