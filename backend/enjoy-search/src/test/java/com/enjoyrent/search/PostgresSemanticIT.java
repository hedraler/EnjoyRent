package com.enjoyrent.search;

import com.enjoyrent.common.business.*;
import com.enjoyrent.infrastructure.worker.WorkerLease;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.Listing;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
@EnabledIfEnvironmentVariable(named="ER_PG_SEARCH_OWNER_PASSWORD",matches=".+")
class PostgresSemanticIT {
    private static final long G=78901237;
    private final ObjectMapper json=new ObjectMapper();
    private final ServiceDirectory here=new ServiceDirectory("exercise","search",Path.of(".").toAbsolutePath());

    private Listing home(long id,long rev,long rent,boolean visible,boolean occupied){
        var snapshot="""
            {"input":{"title":"样例二室一厅","city":"上海市","district":"浦东新区","community":"南园",
             "description":"可养猫","photoFileIds":[11001]},"units":[{"id":%d,"name":"整套","monthlyRentFen":%d,
             "area":58.0,"details":{"orientation":"朝南","toilet":"PRIVATE"}}]}
            """.formatted(id,rent);
        return new Listing(id+100,1L,null,rev,1,visible,"WHOLE",snapshot,
                List.of(id),occupied?List.of(id):List.of(),Instant.EPOCH);
    }

    private List<Float> vector(int dimension){
        var values=new ArrayList<>(Collections.nCopies(VectorFormat.DIM,0.0f));
        values.set(dimension,1.0f);
        return values;
    }

    private SemanticWorker.Result result(SemanticWorker.Task t,List<Float> vector){
        var u=t.unit();
        var original=json.writeValueAsString(Map.of("unitId",Long.toString(t.unitId()),"revision",t.revision(),
                "propertyId",Long.toString(u.propertyId()),"availability","AVAILABLE","city",u.city(),
                "district",u.district(),"rentalMode",u.rentalMode(),"monthlyRentFen",u.monthlyRentFen()));
        String text=u.title()+" "+u.monthlyRentFen();
        String key=VectorFormat.digest(t.template()+":units:"+VectorFormat.digest(original)+":"+text);
        return new SemanticWorker.Result(G,t.unitId(),t.revision(),t.sourceDigest(),t.leaseId(),
                t.model(),t.template(),original,text,key,vector);
    }

    private SemanticController.Ask ask(Long target,Long ceiling,List<Long> exclude){
        return new SemanticController.Ask(G,VectorFormat.MODEL,VectorFormat.TEMPLATE,vector(0),
                "上海市","浦东新区","WHOLE",100L,ceiling,target,exclude,List.of(1L,2L),80);
    }

    @Test void versionFenceLeaseTombstoneAndThreeRecallPlans(){
        int port=Integer.parseInt(System.getenv("MS_PG_PORT"));
        String url="jdbc:postgresql://127.0.0.1:"+port+"/ms_exercise_search?sslmode=disable&stringtype=unspecified";
        var ds=new DriverManagerDataSource(url,"ms_exercise_search_owner",System.getenv("ER_PG_SEARCH_OWNER_PASSWORD"));
        var transactions=new DataSourceTransactionManager(ds);
        var tx=new TransactionTemplate(transactions);
        var jdbc=new JdbcTemplate(ds);
        var db=new BusinessStore(jdbc,new DatabaseDialect(url,"exercise","search"));
        var lease=mock(WorkerLease.class);
        var projection=new SemanticProjection(lease,db,tx,mock(SearchSources.class),json);
        var worker=new SemanticWorker(lease,here,db,tx,json);
        var claim=new SemanticWorker.Claim(G,8);
        tx.executeWithoutResult(status->{
            status.setRollbackOnly();
            jdbc.update("""
                INSERT INTO semantic.generation(generation,environment,model,dimensions,template,phase,scanned)
                VALUES(?,'exercise',?,1024,?,'READY',true)
                """,G,VectorFormat.MODEL,VectorFormat.TEMPLATE);
            jdbc.execute("CREATE TABLE semantic.test_s PARTITION OF semantic.unit_state FOR VALUES IN ("+G+")");
            jdbc.execute("CREATE TABLE semantic.test_v PARTITION OF semantic.unit_vector FOR VALUES IN ("+G+")");
            jdbc.execute("CREATE INDEX ON semantic.test_v USING hnsw (embedding vector_cosine_ops)");
            jdbc.execute("CREATE INDEX ON semantic.test_v USING hnsw ((embedding::halfvec(1024)) halfvec_cosine_ops)");
            jdbc.update("""
                INSERT INTO semantic.active_generation(slot,generation) VALUES('shadow',?)
                ON CONFLICT(slot) DO UPDATE SET generation=excluded.generation
                """,G);
            projection.sync(G,home(1,1,10000,true,false));
            var old=worker.take(claim).getFirst();
            assertEquals("朝南",old.unit().facing());
            assertTrue(old.unit().bath());
            assertEquals(11001L,old.unit().photoFileId());
            assertTrue(worker.take(claim).isEmpty());
            projection.sync(G,home(1,1,10000,false,false));
            projection.sync(G,home(1,1,10000,true,false));
            assertEquals("STALE",worker.complete(result(old,vector(0))).state());
            assertEquals(1,db.count("SELECT count(*) FROM semantic.unit_state WHERE generation=? AND tombstone",G));
            assertTrue(worker.take(claim).isEmpty());
            projection.sync(G,home(1,3,10000,true,false));
            projection.sync(G,home(1,2,50000,false,false));
            projection.sync(G,home(1,3,10000,true,false));
            assertThrows(IllegalStateException.class,()->projection.sync(G,home(1,3,9999,true,false)));
            var missing=worker.take(claim).getFirst();
            assertEquals("MISSING",worker.complete(result(missing,null)).state());
            jdbc.update("UPDATE semantic.task SET available_at=now()-interval '5 seconds' WHERE generation=?",G);
            var retry=worker.take(claim).getFirst();
            assertNotEquals(missing.leaseId(),retry.leaseId());
            assertEquals("STALE",worker.complete(result(missing,vector(0))).state());
            assertEquals("DONE",worker.complete(result(retry,vector(0))).state());
            assertEquals("DONE",worker.complete(result(retry,vector(0))).state());
            projection.sync(G,home(1,4,10000,true,false));
            assertEquals("DONE",worker.complete(result(worker.take(claim).getFirst(),null)).state());
            projection.sync(G,home(2,2,25000,true,false));
            assertEquals("DONE",worker.complete(result(worker.take(claim).getFirst(),vector(1))).state());
            assertEquals(2,db.count("SELECT SUM(units) FROM semantic.region WHERE generation=?",G));
            assertEquals(1,db.count("SELECT COUNT(DISTINCT district) FROM semantic.region WHERE generation=? AND units>0",G));
            for(String plan:List.of("exact","float32","half")){
                var controller=new SemanticController(db,transactions,"exercise","shadow",plan,2,5000,80,0);
                var hits=controller.search(ask(null,null,List.of()));
                assertEquals(List.of(1L,2L),hits.hits().stream().map(SemanticController.Hit::unitId).toList(),plan);
                assertEquals(0,hits.hits().getFirst().distance(),0.00001);
                assertEquals(4,hits.hits().getFirst().revision());
                assertEquals(2,hits.keys().size());
                assertEquals(2L,controller.search(ask(null,null,List.of(1L))).hits().getFirst().unitId());
                assertEquals(1,controller.search(ask(null,15000L,List.of())).hits().size());
                assertTrue(controller.search(ask(2L,15000L,List.of())).hits().isEmpty());
                assertTrue(controller.search(ask(1L,null,List.of(1L))).hits().isEmpty());
            }
            var tenant=JointCandidatesTest.actor("TENANT");
            AssistantCandidates read=(criteria,identity)->{
                assertSame(tenant,identity);
                assertEquals(new SearchController.Ask("整租 安静",null,"上海市","浦东新区","WHOLE",
                        100L,26000L,"rentAsc",200),criteria);
                return List.of(new SearchController.Candidate(1,101,4,0,10000),
                        new SearchController.Candidate(2,102,2,1,25000));
            };
            var joint=new SemanticController(db,transactions,"exercise","shadow","half",2,5000,256,2,read,true);
            assertTrue(joint.context(tenant).data().jointRead());
            for(Long target:Arrays.asList(2L,null)){
                var req=new SemanticController.Ask(G,VectorFormat.MODEL,VectorFormat.TEMPLATE,vector(0),
                        "上海市","浦东新区","WHOLE",100L,26000L,target,List.of(1L),List.of(),80,
                        new SemanticController.Keyword("整租 安静","rentAsc"));
                var joined=joint.candidates(req,tenant).data();
                assertEquals(List.of(2L),joined.keywords().stream().map(SearchController.Candidate::unitId).toList());
                assertEquals(List.of(2L),joined.hits().stream().map(SemanticController.Hit::unitId).toList());
                assertEquals(Set.of(2L),joined.keys().keySet());
            }
            var adaptive=new SemanticController(db,transactions,"exercise","shadow","half",2,5000,256,2);
            var capped=new SemanticController(db,transactions,"exercise","shadow","float32",2,5000,256,1);
            assertTrue(adaptive.useExact(ask(null,null,List.of())));
            assertFalse(capped.useExact(ask(null,null,List.of())));
            assertTrue(capped.useExact(ask(null,15000L,List.of())));
            assertTrue(capped.useExact(ask(null,null,List.of(1L))));
            assertFalse(capped.useExact(ask(null,25000L,List.of())));
            assertEquals(2L,capped.search(ask(null,null,List.of(1L))).hits().getFirst().unitId());
            assertEquals(1L,capped.search(ask(null,10000L,List.of())).hits().getFirst().unitId());
            assertTrue(capped.search(ask(null,9999L,List.of())).hits().isEmpty());
            assertTrue(capped.useExact(ask(1L,null,List.of())));
            assertEquals(1,adaptive.search(ask(null,15000L,List.of())).hits().size());
            var exact=new SemanticController(db,transactions,"exercise","shadow","exact",2,5000,80,0);
            projection.sync(G,home(1,5,21000,true,false));
            var updated=worker.take(claim).getFirst();
            assertTrue(exact.search(ask(1L,null,List.of())).hits().isEmpty());
            assertEquals("MISSING",worker.complete(result(updated,null)).state());
            assertEquals("DONE",worker.complete(result(updated,vector(2))).state());
            assertTrue(exact.search(ask(1L,15000L,List.of())).hits().isEmpty());
            projection.sync(G,home(1,6,21000,true,true));
            assertEquals("STALE",worker.complete(result(updated,vector(2))).state());
            assertEquals(0,db.count("SELECT count(*) FROM semantic.unit_vector WHERE generation=? AND unit_id=1",G));
            assertFalse(exact.search(ask(null,null,List.of())).keys().containsKey(1L));
            assertEquals(1,db.count("SELECT SUM(units) FROM semantic.region WHERE generation=?",G));
            projection.sync(G,home(2,3,25000,false,false));
            assertEquals(0,db.count("SELECT COUNT(*) FROM semantic.region WHERE generation=? AND units>0",G));
            projection.sync(G,home(2,4,25000,true,false));
            assertEquals("DONE",worker.complete(result(worker.take(claim).getFirst(),vector(1))).state());
            assertEquals(1,db.count("SELECT SUM(units) FROM semantic.region WHERE generation=?",G));
        });
        assertEquals(0,db.count("SELECT count(*) FROM semantic.generation WHERE generation=?",G));
        assertEquals(0,db.count("SELECT count(*) FROM semantic.region WHERE generation=?",G));
    }
}
