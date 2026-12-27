package com.enjoyrent.search;

import com.enjoyrent.common.business.*;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.infrastructure.worker.*;
import com.enjoyrent.transport.Inventory.Listing;
import jakarta.annotation.PostConstruct;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** One consumer group. A HomeChanged receipt, ES work and semantic refresh are committed together. */
@Service @WorkerOnly @Slf4j @RequiredArgsConstructor
@ConditionalOnProperty(name="ms.semantic.enabled",havingValue="true")
public class SemanticProjection implements FactHandler {
    private final WorkerLease lease;
    private final BusinessStore db;
    private final TransactionTemplate tx;
    private final SearchSources source;
    private final ObjectMapper json;

    @PostConstruct void checkDatabase(){
        if(!db.postgres())throw new IllegalStateException("Semantic jobs require PostgreSQL");
    }

    public boolean accepts(String service,String event){
        return "property".equals(service) && "HomeChanged".equals(event);
    }

    public void apply(DomainOutbox.Fact fact){
        db.update("""
            INSERT INTO semantic.refresh(generation,property_id,revision)
            SELECT generation,?,? FROM semantic.generation WHERE phase IN ('FILLING','READY')
            ON CONFLICT(generation,property_id) DO UPDATE SET revision=EXCLUDED.revision,
                available_at=clock_timestamp(),attempts=0
            WHERE EXCLUDED.revision>semantic.refresh.revision
            """,fact.id(),fact.version());
    }

    @Scheduled(initialDelay=3000,fixedDelayString="${ms.semantic.poll-ms:750}")
    public void run(){
        lease.require();
        var work=db.list("""
            SELECT generation,property_id,revision FROM semantic.refresh
            WHERE available_at<=clock_timestamp() ORDER BY available_at,generation,property_id LIMIT 32
            """);
        if(!work.isEmpty()){
            try{
                var ids=work.stream().map(row->row.number("property_id")).distinct().toList();
                var homes=new HashMap<Long,Listing>();
                for(var home:source.listings(ids))homes.put(home.id(),home);
                for(var row:work){
                    long generation=row.number("generation"),id=row.number("property_id"),revision=row.number("revision");
                    var home=homes.get(id);
                    if(home==null || home.version()<revision){defer(generation,id,revision);continue;}
                    lease.require();
                    tx.executeWithoutResult(status->{
                        sync(generation,home);
                        db.update("DELETE FROM semantic.refresh WHERE generation=? AND property_id=? AND revision<=?",
                                generation,id,home.version());
                    });
                }
            }catch(RuntimeException error){
                for(var row:work)defer(row.number("generation"),row.number("property_id"),row.number("revision"));
                log.warn("Semantic refresh delayed reason={}",error.getClass().getSimpleName());
            }
        }
        for(var gen:db.list("""
                SELECT generation,cursor_id FROM semantic.generation WHERE phase='FILLING' AND NOT scanned
                ORDER BY generation LIMIT 2
                """)){
            long generation=gen.number("generation"),cursor=gen.number("cursor_id");
            var page=source.homesAfter(cursor);
            lease.require();
            tx.executeWithoutResult(status->{
                long last=cursor;
                for(var home:page){
                    if(home.id()<=last)throw new IllegalStateException("Invalid semantic cursor");
                    sync(generation,home);
                    last=home.id();
                }
                if(db.update("""
                    UPDATE semantic.generation SET cursor_id=?,scanned=?
                    WHERE generation=? AND cursor_id=? AND phase='FILLING' AND NOT scanned
                    """,last,page.length==0,generation,cursor)!=1)throw new IllegalStateException("Cursor moved");
            });
        }
    }

    private void defer(long generation,long id,long revision){
        tx.executeWithoutResult(st->db.update("""
            UPDATE semantic.refresh SET available_at=clock_timestamp()+LEAST(300,2+attempts*5)*interval '1 second',
                attempts=attempts+1 WHERE generation=? AND property_id=? AND revision=?
            """,generation,id,revision));
    }

    void sync(long generation,Listing home){
        var ids=new TreeSet<>(home.units());
        var current=PublicRental.available(json,home,ids);
        for(var row:db.list("SELECT unit_id FROM semantic.unit_state WHERE generation=? AND property_id=? AND NOT tombstone",
                generation,home.id()))ids.add(row.number("unit_id"));
        for(long id:ids){
            var unit=current.get(id);
            String snapshot=unit==null?"":json.writeValueAsString(unit);
            String digest=VectorFormat.digest(snapshot);
            var prior=db.one("""
                INSERT INTO semantic.unit_state AS s(generation,unit_id,property_id,revision,tombstone,
                    source_digest,city,district,mode,rent_fen)
                VALUES(?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(generation,unit_id) DO UPDATE SET revision=EXCLUDED.revision,tombstone=EXCLUDED.tombstone,
                    source_digest=EXCLUDED.source_digest,city=EXCLUDED.city,district=EXCLUDED.district,mode=EXCLUDED.mode,
                    rent_fen=EXCLUDED.rent_fen,doc_key=NULL,content_key=NULL,updated_at=statement_timestamp()
                WHERE s.property_id=EXCLUDED.property_id AND (s.revision<EXCLUDED.revision OR
                    s.revision=EXCLUDED.revision AND NOT s.tombstone AND EXCLUDED.tombstone)
                RETURNING unit_id
                """,generation,id,home.id(),home.version(),unit==null,digest,unit==null?null:SearchSources.city(unit.city()),
                    unit==null?null:unit.district(),unit==null?null:unit.rentalMode(),unit==null?null:unit.monthlyRentFen());
            if(prior==null){
                var row=db.one("""
                    SELECT property_id,revision,tombstone,source_digest FROM semantic.unit_state
                    WHERE generation=? AND unit_id=? FOR UPDATE
                    """,generation,id);
                if(row==null || row.number("property_id")!=home.id() ||
                        row.number("revision")==home.version() && row.number("tombstone")==0 &&
                        !row.text("source_digest").equals(digest))throw new IllegalStateException("同版向量来源冲突");
                continue;
            }
            db.update("DELETE FROM semantic.task WHERE generation=? AND unit_id=?",generation,id);
            if(unit==null)db.update("DELETE FROM semantic.unit_vector WHERE generation=? AND unit_id=?",generation,id);
            else db.update("""
                INSERT INTO semantic.task(generation,unit_id,revision,source_digest,snapshot) VALUES(?,?,?,?,CAST(? AS jsonb))
                """,generation,id,home.version(),digest,snapshot);
        }
    }
}
