package com.enjoyrent.booking.service;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.*;
import java.time.*;
import java.util.*;
import java.util.function.*;
import lombok.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

/**
 * PREPARE 先于任何有副作用的外部请求落盘。业务提交与 CONFIRM 在同一个事务内。
 * 进程消失时只有超时且仍是 PREPARE 的操作可以撤销，锁行决定确认与撤销的唯一赢家。
 */
@Service
@Slf4j
public class TradeReservations {
    private final BusinessStore db;
    private final TradeDirectory directory;
    private final ObjectMapper json;
    private final TransactionTemplate local;
    private final TransactionTemplate readSnapshot;
    private final TradeDrill drill;

    public TradeReservations(BusinessStore db,TradeDirectory directory,ObjectMapper json,
                             PlatformTransactionManager manager,TradeDrill drill){
        this.db=db;
        this.directory=directory;
        this.json=json;
        this.drill=drill;
        readSnapshot=new TransactionTemplate(manager);
        readSnapshot.setReadOnly(true);
        readSnapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        local=new TransactionTemplate(manager);
        local.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        local.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** A concurrent attempt has not reached a final outcome. Do not classify it as a business rejection. */
    static final class InProgress extends ResponseStatusException {
        InProgress(){super(HttpStatus.CONFLICT,"该操作正在核对，请按原请求号查询");}
    }

    public record Budget(String prefix,long owner,String purpose,long amount){}
    public record Prepared(String operation,Listing home,Long hold,String address,Attribution.Source source){}
    public record Commit<T>(T result,long target){}
    public <T>T snapshot(Supplier<T> read){return readSnapshot.execute(s->read.get());}
    public <T>T transaction(Supplier<T> action){return local.execute(s->action.get());}

    public <T>T run(String scope,String purpose,long unit,long actor,Listing home,Budget budget,
                    Runnable preflight,Function<Prepared,Commit<T>> action){
        String op=UUID.randomUUID().toString().replace("-","");
        Order order=new Order(op,unit,actor,purpose,home.version());
        Funds.Command funds=budget==null?null:Funds.Command.reserve(budget.prefix()+"_"+op,
                budget.owner(),budget.purpose(),budget.amount());
        try{
            local.executeWithoutResult(t->db.update((db.postgres() ? """
                INSERT INTO trade_attempt(operation_id,scope_key,state,selection,funds,next_at)
                VALUES(?,?,'PREPARE',?,?,statement_timestamp()+interval '45 second')
                """ : """
                INSERT INTO trade_attempt(operation_id,scope_key,state,selection,funds,next_at)
                VALUES(?,?,'PREPARE',?,?,CURRENT_TIMESTAMP(3)+INTERVAL 45 SECOND)
                """),op,scope,json.writeValueAsString(order),funds==null?null:json.writeValueAsString(funds)));
        }catch(DuplicateKeyException busy){throw new InProgress();}

        try {
            reserveInventory(order);
            String address=purpose.equals("BOOK")?directory.inventory("address",new Lookup(op),Address.class).address():null;
            Long hold=funds==null?null:reserveFunds(funds);
            if(funds!=null)drill.checkpoint("after-reserve");
            preflight.run();
            var source=purpose.equals("BOOK")?directory.attribution(actor,unit,null):null;
            var done=local.execute(t->{
                Row row=db.one("SELECT state,next_at>CURRENT_TIMESTAMP(3) live FROM trade_attempt WHERE operation_id=? FOR UPDATE",op);
                if(row==null || !"PREPARE".equals(row.text("state")) || row.number("live")==0)
                    throw conflict("预留已撤销，请重试");
                var commit=action.apply(new Prepared(op,home,hold,address,source));
                boolean keep=!"CHANGE".equals(purpose);
                db.update("""
                    INSERT INTO inventory_link(operation_id,kind,subject,unit_id,wanted) VALUES(?,?,?,?,?)
                    """,op,purpose,commit.target(),unit,keep?"ACTIVE":"RELEASED");
                db.update("""
                    UPDATE trade_attempt SET state='CONFIRM',target_kind=?,target_id=?,next_at=CURRENT_TIMESTAMP(3)
                    WHERE operation_id=?
                    """,purpose,commit.target(),op);
                return commit;
            });
            synchronize(op);
            return done.result();
        } catch(RuntimeException failed){
            local.executeWithoutResult(t->db.update("""
                UPDATE trade_attempt SET state='ABORT',next_at=CURRENT_TIMESTAMP(3)
                WHERE operation_id=? AND state='PREPARE'
                """,op));
            compensate(op);
            throw failed;
        }
    }
    private void reserveInventory(Order order){
        Result answer;
        try{
            answer=directory.inventory("hold",order,Result.class);
        }catch(ResponseStatusException error){
            if(error.getStatusCode().is4xxClientError())throw error;
            try{answer=directory.inventory("status",new Lookup(order.operation()),Result.class);}
            catch(ResponseStatusException unknown){throw error;}
        }
        if(!answer.operation().equals(order.operation()) || answer.unit()!=order.unit() ||
              !answer.phase().equals("HELD") || answer.version()!=order.version() || answer.actor()!=order.actor() ||
              !answer.purpose().equals(order.purpose()))throw conflict("出租单元预留未获确认");
    }
    private Long reserveFunds(Funds.Command command){
        Funds.Receipt answer;
        try{
            answer=wallet("execute",command);
            drill.checkpoint("lost-reserve-reply");
        }catch(ResponseStatusException error){
            if(error.getStatusCode().is4xxClientError())throw error;
            answer=wallet("status",command);
        }
        if(!"DONE".equals(answer.state()) || answer.reservation()==null)throw conflict("资金预留未确认");
        return answer.reservation();
    }
    public Funds.Receipt wallet(String method,Funds.Command command){
        var got=directory.call("wallet","/internal/wallet/"+method,command,Funds.Receipt.class);
        if(!got.key().equals(command.key()))throw new IllegalStateException("钱包回执编号不匹配");
        return got;
    }

    private void compensate(String op){
        Row row=db.one("SELECT * FROM trade_attempt WHERE operation_id=? AND state='ABORT'",op);
        if(row==null)return;
        Order order=json.readValue(row.text("selection"),Order.class);
        boolean ok=true;
        if(row.text("funds")!=null){
            try{
                var command=json.readValue(row.text("funds"),Funds.Command.class);
                if(!wallet("cancel",command).state().equals("CANCELLED"))ok=false;
            }catch(RuntimeException unavailable){ok=false;}
        }
        try{
            Result released=directory.inventory("abort",order,Result.class);
            ok&=released.phase().equals("RELEASED");
        }catch(RuntimeException unavailable){ok=false;}
        if(!ok)log.warn("compensation_pending operation={}",op);
        boolean complete=ok;
        local.executeWithoutResult(t->db.update((db.postgres() ? """
            UPDATE trade_attempt SET state=?,next_at=statement_timestamp()+LEAST(90,2+failures*3)*interval '1 second',
              failures=failures+? WHERE operation_id=? AND state='ABORT'
            """ : """
            UPDATE trade_attempt SET state=?,next_at=TIMESTAMPADD(SECOND,LEAST(90,2+failures*3),CURRENT_TIMESTAMP(3)),
              failures=failures+? WHERE operation_id=? AND state='ABORT'
            """),complete?"VOID":"ABORT",complete?0:1,op));
    }

    private void synchronize(String op){
        Row row=db.one("SELECT * FROM inventory_link WHERE operation_id=? AND revision<>applied",op);
        if(row==null)return;
        long revision=row.number("revision");
        try{
            boolean active=row.text("wanted").equals("ACTIVE");
            var result=directory.inventory("finish",new Finish(op,active,row.time("expires_at"),revision),Result.class);
            if(!op.equals(result.operation()) || result.unit()!=row.number("unit_id") || !row.text("wanted").equals(result.phase()))throw conflict("房源占用回执已变化");
            local.executeWithoutResult(t->{
                int matched=db.update("""
                    UPDATE inventory_link SET applied=? WHERE operation_id=? AND revision=?
                    """,revision,op,revision);
                if(matched==1)db.update("UPDATE trade_attempt SET state='DONE' WHERE operation_id=? AND state='CONFIRM'",op);
            });
        }catch(RuntimeException unavailable){
            log.warn("inventory_confirmation_pending operation={} reason={}",op,unavailable.getClass().getSimpleName());
            local.executeWithoutResult(t->db.update((db.postgres() ? """
                UPDATE inventory_link SET retry_at=statement_timestamp()+interval '3 second' WHERE operation_id=? AND revision=?
                """ : """
                UPDATE inventory_link SET retry_at=CURRENT_TIMESTAMP(3)+INTERVAL 3 SECOND WHERE operation_id=? AND revision=?
                """),op,revision));
        }
    }

    enum Recovery { COMPENSATE, SYNCHRONIZE }

    /** 与自动扫描共用原有补偿和同步动作。进行中的 PREPARE 仍归业务请求裁决。 */
    static Recovery recoveryFor(String state, boolean unexpired, boolean unapplied) {
        if ("PREPARE".equals(state)) {
            if (unexpired) throw conflict("交易预留尚在有效期内，请稍后按原号核对");
            return Recovery.COMPENSATE;
        }
        if ("ABORT".equals(state)) return Recovery.COMPENSATE;
        if (unapplied && (state == null || "CONFIRM".equals(state) || "DONE".equals(state))) {
            return Recovery.SYNCHRONIZE;
        }
        if ("CONFIRM".equals(state)) throw conflict("未找到待同步的房源版本，请核对原操作");
        throw missing();
    }

    public void retry(String op) {
        Recovery action = transaction(() -> {
            Row attempt = db.one("""
                SELECT state,next_at>CURRENT_TIMESTAMP(3) live FROM trade_attempt WHERE operation_id=? FOR UPDATE
                """, op);
            String state = attempt == null ? null : attempt.text("state");
            boolean pending = db.count("""
                SELECT COUNT(*) FROM inventory_link WHERE operation_id=? AND revision<>applied
                """, op) == 1;
            Recovery plan = recoveryFor(state, attempt != null && attempt.number("live") != 0, pending);
            if ("PREPARE".equals(state)) {
                if (db.update("""
                    UPDATE trade_attempt SET state='ABORT',next_at=CURRENT_TIMESTAMP(3)
                    WHERE operation_id=? AND state='PREPARE' AND next_at<=CURRENT_TIMESTAMP(3)
                    """, op) != 1) throw conflict("交易预留状态已变化");
            }
            return plan;
        });
        if (action == Recovery.COMPENSATE) compensate(op);
        else synchronize(op);
    }

    @Scheduled(initialDelay=1000,fixedDelay=800)
    public void recover(){
        local.executeWithoutResult(t->db.update((db.postgres() ? """
            UPDATE trade_attempt SET state='ABORT' WHERE operation_id IN (SELECT operation_id FROM trade_attempt WHERE state='PREPARE' AND next_at<=statement_timestamp() ORDER BY next_at,operation_id LIMIT 40 FOR UPDATE SKIP LOCKED)
            """ : """
            UPDATE trade_attempt SET state='ABORT' WHERE state='PREPARE' AND next_at<=CURRENT_TIMESTAMP(3) LIMIT 40
            """)));
        for(var row:db.list("SELECT operation_id FROM trade_attempt WHERE state='ABORT' AND next_at<=CURRENT_TIMESTAMP(3) ORDER BY next_at LIMIT 20"))
            compensate(row.text("operation_id"));
        for(var row:db.list("""
            SELECT operation_id FROM inventory_link WHERE revision<>applied AND retry_at<=CURRENT_TIMESTAMP(3)
            ORDER BY retry_at LIMIT 40
            """))synchronize(row.text("operation_id"));
    }
}
