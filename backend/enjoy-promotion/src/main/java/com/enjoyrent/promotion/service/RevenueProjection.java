package com.enjoyrent.promotion.service;

import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Workspace.Revenue;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 用结算、冲正的单向状态版本防止迟到结算覆盖冲正，回填与实时投递使用同样的写入路径。 */
@Component
@lombok.extern.slf4j.Slf4j
@RequiredArgsConstructor
public class RevenueProjection implements FactHandler {
    private final JdbcTemplate jdbc;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private final InternalClient rpc;
    private final TransactionTemplate tx;
    private volatile boolean ready;
    private long after;

    private Revenue[] page(long cursor,int size){
        return rpc.call("trade","/internal/workspace/revenue",new Display.Page(cursor,size),Revenue[].class);
    }
    @Scheduled(initialDelay=4000,fixedDelay=20000)
    public void bootstrap(){
        if(ready)return;
        try {
            while(true){
                var batch=page(after,250);
                for(var row:batch){
                    tx.executeWithoutResult(status->save(row));
                    after=row.reward();
                }
                if(batch.length<250){
                    ready=true;
                    log.info("Creator revenue projection ready through {}",after);
                    return;
                }
            }
        } catch(org.springframework.web.server.ResponseStatusException e) {
            if(!e.getStatusCode().is5xxServerError())throw e;
            log.warn("Creator revenue synchronization deferred after {} status={}",after,e.getStatusCode().value());
        }
    }
    @Override public boolean accepts(String source,String type){
        return source.equals("trade") && type.equals("CreatorRevenueChanged");
    }
    @Override public Runnable prepare(DomainOutbox.Fact event){
        var row=page(event.id()-1,1);
        if(row.length!=1 || row[0].reward()!=event.id() || row[0].revision()<event.version())
            throw new IllegalStateException("收益尚未确认");
        return ()->save(row[0]);
    }
    @Override public void apply(DomainOutbox.Fact event){throw new IllegalStateException("先核对奖励");}

    private void save(Revenue row){
        jdbc.update((dialect.postgres()
                ? "INSERT INTO creator_reward_version(reward_id,revision) VALUES(?,0) ON CONFLICT(reward_id) DO NOTHING"
                : "INSERT IGNORE INTO creator_reward_version(reward_id,revision) VALUES(?,0)"),row.reward());
        int accepted=jdbc.update("UPDATE creator_reward_version SET revision=? WHERE reward_id=? AND revision<?",
                row.revision(),row.reward(),row.revision());
        if(accepted==1)jdbc.update((dialect.postgres() ? """
            INSERT INTO creator_reward_summary(reward_id,creator_user_id,net_fen) VALUES(?,?,?)
            ON CONFLICT(reward_id) DO UPDATE SET net_fen=EXCLUDED.net_fen
            """ : """
            INSERT INTO creator_reward_summary(reward_id,creator_user_id,net_fen) VALUES(?,?,?) AS v
            ON DUPLICATE KEY UPDATE net_fen=v.net_fen
            """),row.reward(),row.creator(),row.net());
    }
}
