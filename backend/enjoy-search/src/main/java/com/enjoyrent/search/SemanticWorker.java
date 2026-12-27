package com.enjoyrent.search;

import com.enjoyrent.common.business.*;
import com.enjoyrent.infrastructure.worker.*;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

/** A dedicated internal principal may only claim and complete reviewed public projection work. */
@RestController @WorkerOnly @RequiredArgsConstructor
@ConditionalOnProperty(name="ms.semantic.enabled",havingValue="true")
public class SemanticWorker {
    private final WorkerLease lease;
    private final ServiceDirectory here;
    private final BusinessStore db;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    public record Claim(long generation,int limit){}
    public record Task(long generation,long unitId,long revision,String sourceDigest,UUID leaseId,
                       String model,String template,int dimensions,PublicRental.Unit unit){}
    public record Result(long generation,long unitId,long revision,String sourceDigest,UUID leaseId,
                         String model,String template,String original,String text,String docKey,List<Float> vector){}
    public record Receipt(long unitId,String state){}

    @PostMapping("/internal/semantic/claim")
    public List<Task> claim(@RequestBody Claim claim){
        InternalClient.require("vector-worker");
        return take(claim);
    }

    List<Task> take(Claim claim){
        lease.require();
        if(claim.generation()<1 || claim.limit()<1 || claim.limit()>8)throw bad("任务批量无效");
        return tx.execute(status->db.list("""
            WITH next AS (
              SELECT t.generation,t.unit_id FROM semantic.task t JOIN semantic.generation g USING(generation)
              WHERE t.generation=? AND t.available_at<=clock_timestamp() AND g.phase IN ('FILLING','READY')
              AND g.environment=? ORDER BY t.available_at,t.unit_id LIMIT ? FOR UPDATE OF t SKIP LOCKED
            )
            UPDATE semantic.task t SET lease_id=gen_random_uuid(),
                   available_at=clock_timestamp()+interval '120 seconds',attempts=t.attempts+1
            FROM next WHERE t.generation=next.generation AND t.unit_id=next.unit_id
            RETURNING t.generation,t.unit_id,t.revision,t.lease_id,t.source_digest,t.snapshot::text AS snapshot
            """,claim.generation(),here.env(),claim.limit()).stream().map(row->new Task(row.number("generation"),
                    row.number("unit_id"),row.number("revision"),row.text("source_digest"),UUID.fromString(row.text("lease_id")),
                    VectorFormat.MODEL,VectorFormat.TEMPLATE,VectorFormat.DIM,
                    json.readValue(row.text("snapshot"),PublicRental.Unit.class))).toList());
    }

    @PostMapping("/internal/semantic/commit")
    public List<Receipt> commit(@RequestBody List<Result> results){
        InternalClient.require("vector-worker");
        if(results.isEmpty() || results.size()>8 || results.stream().anyMatch(Objects::isNull))throw bad("提交批量无效");
        return results.stream().map(this::complete).toList();
    }

    Receipt complete(Result r){
        lease.require();
        if(!VectorFormat.MODEL.equals(r.model()) || !VectorFormat.TEMPLATE.equals(r.template()) ||
                r.leaseId()==null || r.generation()<1 || r.revision()<0 || r.unitId()<1 ||
                r.original()==null || r.original().length()>32000 || r.text()==null || r.text().isBlank()
                || r.text().length()>16000 || !VectorFormat.digest(r.template()+":units:"+
                VectorFormat.digest(r.original())+":"+r.text()).equals(r.docKey()))throw bad("文档摘要无效");
        var input=json.readTree(r.original());
        String vector=r.vector()==null?null:VectorFormat.literal(r.vector());
        String content=VectorFormat.digest(here.env()+":"+r.model()+":"+VectorFormat.DIM+":"+r.template()+":"+
                r.unitId()+":"+VectorFormat.digest(r.text()));
        return tx.execute(status->{
            var state=db.one("""
                SELECT s.property_id,s.revision,s.tombstone,s.source_digest,s.city,s.district,s.mode,s.rent_fen,s.doc_key
                FROM semantic.unit_state s JOIN semantic.generation g USING(generation)
                WHERE s.generation=? AND s.unit_id=? AND g.environment=? AND g.phase IN ('FILLING','READY') FOR UPDATE OF s
                """,r.generation(),r.unitId(),here.env());
            if(state==null || state.number("revision")!=r.revision() || state.number("tombstone")==1
                    || !state.text("source_digest").equals(r.sourceDigest()))return new Receipt(r.unitId(),"STALE");
            if(!Long.toString(r.unitId()).equals(input.path("unitId").asString("")) ||
                    input.path("revision").asLong(-1)!=r.revision() || !"AVAILABLE".equals(input.path("availability").asString("")) ||
                    !Long.toString(state.number("property_id")).equals(input.path("propertyId").asString("")) ||
                    !state.text("city").equals(SearchSources.city(input.path("city").asString(""))) ||
                    !state.text("district").equals(input.path("district").asString("")) ||
                    !state.text("mode").equals(input.path("rentalMode").asString("")) ||
                    state.number("rent_fen")!=input.path("monthlyRentFen").asLong(-1))throw bad("公开资料不一致");
            if(r.docKey().equals(state.text("doc_key")))return new Receipt(r.unitId(),"DONE");
            if(db.one("""
                SELECT unit_id FROM semantic.task WHERE generation=? AND unit_id=? AND revision=? AND source_digest=?
                AND lease_id=? AND available_at>clock_timestamp() FOR UPDATE
                """,r.generation(),r.unitId(),r.revision(),r.sourceDigest(),r.leaseId())==null)
                return new Receipt(r.unitId(),"STALE");
            if(db.count("""
                SELECT COUNT(*) FROM semantic.unit_vector WHERE generation=? AND unit_id=? AND content_key=?
                """,r.generation(),r.unitId(),content)==0){
                if(vector==null)return new Receipt(r.unitId(),"MISSING");
                db.update("""
                    INSERT INTO semantic.unit_vector AS v(generation,unit_id,content_key,embedding)
                    VALUES(?,?,?,CAST(? AS vector(1024)))
                    ON CONFLICT(generation,unit_id) DO UPDATE SET content_key=EXCLUDED.content_key,embedding=EXCLUDED.embedding
                    WHERE v.content_key<>EXCLUDED.content_key
                    """,r.generation(),r.unitId(),content,vector);
            }
            db.update("""
                UPDATE semantic.unit_state SET doc_key=?,content_key=?,updated_at=statement_timestamp()
                WHERE generation=? AND unit_id=?
                """,r.docKey(),content,r.generation(),r.unitId());
            if(db.update("""
                DELETE FROM semantic.task WHERE generation=? AND unit_id=? AND lease_id=? AND available_at>clock_timestamp()
                """,r.generation(),r.unitId(),r.leaseId())!=1)throw conflict("任务租约已过期");
            return new Receipt(r.unitId(),"DONE");
        });
    }
}
