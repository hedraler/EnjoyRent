package com.enjoyrent.search;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.infrastructure.checkpoint.VersionDigest;
import com.enjoyrent.transport.Display;
import java.util.*;
import java.security.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 每个环境一个写入器。新旧代都接收变更，ES 外部版本与本地检查点共同防乱序写。 */
@com.enjoyrent.infrastructure.worker.WorkerOnly
@Service @Slf4j @RequiredArgsConstructor
public class IndexCatalog implements FactHandler {
    private final com.enjoyrent.infrastructure.worker.WorkerLease lease;
    private final TransactionTemplate tx;
    private final ElasticIndex es;
    private final BusinessStore db;
    private final SearchSources source;
    private final ObjectMapper json;
    private volatile boolean initialized;
    @org.springframework.beans.factory.annotation.Value("${ms.search.pause-file:}")
    private String pauseFile;
    private static final List<String> KINDS=List.of("units","posts");

    @Scheduled(initialDelay=1500,fixedDelay=8000)
    public synchronized void startup(){
        if(initialized)return;
        lease.require();
        try {
            for(String kind:KINDS){
                String active=es.active(kind);
                var pending=db.one("SELECT generation FROM index_generation WHERE kind=? AND phase IN ('FILLING','READY') ORDER BY started_at DESC LIMIT 1",kind);
                if(pending!=null)fill(kind,pending.text("generation"));
                else if(active==null)rebuild(kind);
                else {
                    // An alias may have switched just before a crash. The cluster is authoritative.
                    recordLive(kind,active);
                    verify(active);
                }
            }
            initialized=true;
            log.info("Both search aliases ready");
        }catch(RuntimeException e){log.warn("Search initialization will resume, reason={}",e.getClass().getSimpleName());}
    }
    public boolean accepts(String service,String type){
        return (service.equals("promotion") && Set.of("POST_CREATED","POST_RANK_CHANGED").contains(type))
                || service.equals("property") && type.equals("HomeChanged");
    }
    /** The event receipt and all target generations are committed by FactRelay in one transaction. */
    public void apply(DomainOutbox.Fact event){
        if(paused())throw new IllegalStateException("搜索同步已暂停，保留待消费事件");
        String kind=event.source().equals("promotion")?"posts":"units";
        if(db.update("""
            INSERT INTO index_work(source,event_id,kind,generation,object_id,min_version)
            SELECT ?,?,kind,generation,?,? FROM index_generation
            WHERE kind=? AND phase IN ('LIVE','STANDBY','READY','FILLING')
            """,event.source(),event.key(),event.id(),event.version(),kind)==0)
            throw new IllegalStateException("索引未就绪");
    }

    private boolean paused(){
        return pauseFile!=null && !pauseFile.isBlank() && java.nio.file.Files.exists(java.nio.file.Path.of(pauseFile));
    }

    private record Work(long id,long token,String generation,String kind,long object,long version,int failures){}
    private Work claim(){
        return tx.execute(status->{
            var row=db.one("""
                    SELECT id,token,generation,kind,object_id,min_version,failures FROM index_work
                    WHERE available_at<=CURRENT_TIMESTAMP(3) AND failures<20
                    ORDER BY available_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """);
            if(row==null)return null;
            long id=row.number("id");
            db.update(db.postgres() ?
                    "UPDATE index_work SET token=token+1,available_at=clock_timestamp()+interval '45 seconds' WHERE id=?" :
                    "UPDATE index_work SET token=token+1,available_at=NOW(3)+INTERVAL 45 SECOND WHERE id=?",id);
            return new Work(id,row.number("token")+1,row.text("generation"),row.text("kind"),
                    row.number("object_id"),row.number("min_version"),(int)row.number("failures"));
        });
    }

    @Scheduled(initialDelay=2000,fixedDelayString="${ms.search.delivery-ms:250}")
    public synchronized void dispatch(){
        if(paused())return;
        for(int i=0;i<32;i++){
            lease.require();
            Work task=claim();
            if(task==null)return;
            try{
                var batch=source.current(task.kind(),task.object());
                if(batch.objects()!=1 || batch.docs().isEmpty() ||
                        batch.docs().stream().anyMatch(d->(long)d.get("version")<task.version()))
                    throw new IllegalStateException("来源版本尚未到达");
                write(task.generation(),batch.docs(),task);
            }catch(RuntimeException failure){
                int delay=Math.min(300,1<<Math.min(9,task.failures()));
                tx.executeWithoutResult(st->db.update(db.postgres() ?
                        "UPDATE index_work SET failures=failures+1,available_at=clock_timestamp()+?*interval '1 second' WHERE id=? AND token=?" :
                        "UPDATE index_work SET failures=failures+1,available_at=TIMESTAMPADD(SECOND,?,NOW(3)) WHERE id=? AND token=?",
                        delay,task.id(),task.token()));
                log.warn("indexWork={} generation={} attempt={} cause={}",task.id(),task.generation(),task.failures()+1,
                        failure.getClass().getSimpleName());
                if(task.failures()>=19)log.error("index_work needs review, id={}",task.id());
                return;
            }
        }
    }

    public synchronized String rebuild(String kind){
        lease.require();
        es.alias(kind);
        var pending=db.one("SELECT generation FROM index_generation WHERE kind=? AND phase IN ('FILLING','READY') LIMIT 1",kind);
        String next=pending==null?es.name(kind):pending.text("generation");
        if(pending==null)tx.executeWithoutResult(st->db.update("INSERT INTO index_generation(kind,generation) VALUES(?,?)",kind,next));
        fill(kind,next);
        return next;
    }

    private void fill(String kind,String next){
        es.ensure(next);
        Display.IndexBoundary start=source.boundary(kind);
        for(int pass=1;pass<=3;pass++){
            long cursor=scan(kind,next);
            dispatch();
            if(db.count("SELECT COUNT(*) FROM index_work WHERE generation=?",next)>0)
                throw conflict("索引仍有待处理任务，保留原别名");
            verify(next);
            var indexed=tx.execute(status -> VersionDigest.measure(after -> db.list("""
                    SELECT object_id,version FROM index_checkpoint
                    WHERE generation=? AND object_id>? ORDER BY object_id LIMIT 1024
                    """,next,after)));
            // Auto-increment sequence alone cannot detect out-of-order commits. Compare every ID/version.
            var end=source.boundary(kind);
            if(end.eventPosition()<start.eventPosition())throw new IllegalStateException("来源事件位置倒退");
            boolean matched=end.revisions().equals(indexed);
            log.info("indexBoundary kind={} generation={} pass={} from={} through={} sourceRows={} indexedRows={} match={}",
                    kind,next,pass,start.eventPosition(),end.eventPosition(),end.revisions().count(),indexed.count(),matched);
            if(matched){
                tx.executeWithoutResult(st->db.update("UPDATE index_generation SET phase='READY' WHERE generation=?",next));
                lease.require();
                es.activate(kind,next);
                recordLive(kind,next);
                log.info("Activated {} through {} at source event {}",next,cursor,end.eventPosition());
                return;
            }
            // The cursor may predate a change to an earlier object. Reuse checkpoints, write only newer versions.
            tx.executeWithoutResult(st->db.update("""
                    UPDATE index_generation SET phase='FILLING',cursor_id=0 WHERE generation=?
                    """,next));
            start=end;
        }
        throw conflict("索引仍有变更，保留原别名，请稍后续建");
    }

    private long scan(String kind,String next){
        long cursor=db.count("SELECT cursor_id FROM index_generation WHERE generation=?",next);
        while(true){
            var batch=source.page(kind,cursor,kind.equals("posts")?200:100);
            if(batch.objects()==0)return cursor;
            if(batch.last()<=cursor)throw new IllegalStateException("快照游标未前进");
            write(next,batch.docs(),null);
            tx.executeWithoutResult(st->db.update("UPDATE index_generation SET cursor_id=? WHERE generation=?",batch.last(),next));
            cursor=batch.last();
        }
    }
    private void recordLive(String kind,String next){
        tx.executeWithoutResult(st->{
            if(db.count("SELECT COUNT(*) FROM index_generation WHERE kind=? AND generation=?",kind,next)!=1)
                throw new IllegalStateException("索引没有可信的本地检查点");
            db.update("UPDATE index_generation SET phase='STANDBY' WHERE kind=? AND phase='LIVE' AND generation<>?",kind,next);
            db.update("UPDATE index_generation SET phase='LIVE' WHERE generation=?",next);
        });
    }
    private String hash(Map<String,Object> doc){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(doc)));}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private void write(String next,List<Map<String,Object>> docs,Work task){
        if(docs.isEmpty())return;
        lease.require();
        var revisions=new HashMap<Long,BusinessStore.Row>();
        String slots=String.join(",",Collections.nCopies(docs.size(),"?"));
        var args=new ArrayList<Object>();
        args.add(next);
        docs.forEach(doc->args.add(doc.get("id")));
        for(var r:db.list("SELECT object_id,version,digest FROM index_checkpoint WHERE generation=? AND object_id IN ("+slots+")",args.toArray()))
            revisions.put(r.number("object_id"),r);
        var changes=docs.stream().filter(d->{
            var existing=revisions.get((Long)d.get("id"));
            if(existing==null)return true;
            long version=(long)d.get("version");
            if(existing.number("version")==version && !hash(d).equals(existing.text("digest")))
                throw new IllegalStateException("同版索引内容不一致");
            return existing.number("version")<version;
        }).toList();
        var written=changes.isEmpty()?changes:es.bulk(next,changes);
        boolean complete=written.size()==changes.size();
        lease.require();
        tx.executeWithoutResult(st->{
            if(task!=null && db.one(db.postgres() ?
                    "SELECT id FROM index_work WHERE id=? AND token=? AND available_at>clock_timestamp() FOR UPDATE" :
                    "SELECT id FROM index_work WHERE id=? AND token=? AND available_at>NOW(3) FOR UPDATE",
                    task.id(),task.token())==null)throw new IllegalStateException("索引任务已被接管");
            checkpoint(next,written);
            if(task!=null && complete && db.update("DELETE FROM index_work WHERE id=? AND token=?",task.id(),task.token())!=1)
                throw new IllegalStateException("索引任务令牌已失效");
        });
        if(!complete)throw ElasticIndex.unavailable();
    }

    private void checkpoint(String next,List<Map<String,Object>> changes){
        for(int start=0;start<changes.size();start+=200){
            var page=changes.subList(start,Math.min(changes.size(),start+200));
            List<Object> bind=new ArrayList<>(page.size()*5);
            for(var d:page){
                Collections.addAll(bind,next,d.get("id"),d.get("version"),d.get("visible"),hash(d));
            }
            String values=String.join(",",Collections.nCopies(page.size(),"(?,?,?,?,?)"));
            db.update((db.postgres()?"""
                INSERT INTO index_checkpoint(generation,object_id,version,visible,digest)
                VALUES %s ON CONFLICT(generation,object_id) DO UPDATE SET
                  visible=EXCLUDED.visible,digest=EXCLUDED.digest,version=EXCLUDED.version,
                  recorded_at=statement_timestamp()
                WHERE EXCLUDED.version>index_checkpoint.version
                """:"""
                INSERT INTO index_checkpoint(generation,object_id,version,visible,digest)
                VALUES %s AS n ON DUPLICATE KEY UPDATE
                  visible=IF(n.version>index_checkpoint.version,n.visible,index_checkpoint.visible),
                  digest=IF(n.version>index_checkpoint.version,n.digest,index_checkpoint.digest),
                  version=GREATEST(n.version,index_checkpoint.version)
                """).formatted(values),bind.toArray());
        }
    }
    private void verify(String next){
        es.refresh(next);
        if(es.count(next)!=db.count("SELECT COUNT(*) FROM index_checkpoint WHERE generation=?",next))
            throw new IllegalStateException("索引数量不符");
        for(var r:db.list("SELECT object_id,version,visible,digest FROM index_checkpoint WHERE generation=? ORDER BY object_id LIMIT 5",next)){
            var d=es.sample(next,r.number("object_id"));
            if(d.path("version").asLong()!=r.number("version") || d.path("visible").asBoolean()!=(r.number("visible")==1)
                || !r.text("digest").equals(hash(json.convertValue(d,new tools.jackson.core.type.TypeReference<TreeMap<String,Object>>(){}))))
                throw new IllegalStateException("索引抽检不符");
        }
    }
    public synchronized String rollback(String kind){
        lease.require();
        es.alias(kind);
        var prior=db.one("SELECT generation FROM index_generation WHERE kind=? AND phase='STANDBY' ORDER BY synced_at DESC LIMIT 1",kind);
        if(prior==null)throw conflict("尚无可回退版本");
        String target=prior.text("generation");
        // Re-scan from the sources, including tombstones, before switching back.
        tx.executeWithoutResult(st->db.update("UPDATE index_generation SET cursor_id=0,phase='FILLING' WHERE generation=?",target));
        fill(kind,target);
        return target;
    }
}
