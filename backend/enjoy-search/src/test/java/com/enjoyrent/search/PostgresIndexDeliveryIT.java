package com.enjoyrent.search;

import com.enjoyrent.common.business.*;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.infrastructure.messaging.DomainOutbox.*;
import com.enjoyrent.infrastructure.worker.WorkerLease;
import com.enjoyrent.transport.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
@EnabledIfEnvironmentVariable(named="ER_PG_SEARCH_OWNER_PASSWORD",matches=".+")
class PostgresIndexDeliveryIT {
    @Test void receiptOutagePartialBulkAndLeaseExpiry() {
        int port=Integer.parseInt(System.getenv("MS_PG_PORT"));
        String url="jdbc:postgresql://127.0.0.1:"+port+"/ms_exercise_search?sslmode=disable&stringtype=unspecified";
        try(var ds=new SingleConnectionDataSource(url,"ms_exercise_search_owner",
                System.getenv("ER_PG_SEARCH_OWNER_PASSWORD"),true)) {
            var jdbc=new JdbcTemplate(ds);
            for(String name:List.of("event_receipt","index_generation","index_work","index_checkpoint")){
                jdbc.execute("CREATE TEMP TABLE "+name+" (LIKE public."+name+" INCLUDING ALL)");
            }
            var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
            var dialect=new DatabaseDialect(url,"exercise","search");
            var db=new BusinessStore(jdbc,dialect);
            var lease=mock(WorkerLease.class);
            var sources=mock(SearchSources.class);
            var es=mock(ElasticIndex.class);
            var json=new ObjectMapper();
            var here=new ServiceDirectory("exercise","search",Path.of(".").toAbsolutePath());
            var beans=new DefaultListableBeanFactory();
            var catalog=new IndexCatalog(lease,tx,es,db,sources,json);
            beans.registerSingleton("catalog",catalog);
            var fail=new AtomicBoolean(true);
            beans.registerSingleton("otherProjection",new FactHandler(){
                public boolean accepts(String source,String type){return true;}
                public void apply(Fact event){
                    if(fail.get())throw new IllegalStateException("simulated projection failure");
                }
            });
            var relay=new FactRelay(lease,beans.getBeanProvider(RocketMqClients.class),
                    beans.getBeanProvider(FactHandler.class),here,mock(Trust.class),jdbc,dialect,tx,json);
            var event=new Fact("property","sample-change","HomeChanged",2,"HOME",708L,3L,
                    Instant.now(),json.createObjectNode(),Channel.FACT,null,UUID.randomUUID().toString());
            var signed=new Signed(json.writeValueAsBytes(event),"isolated-test");
            jdbc.update("INSERT INTO index_generation(kind,generation,phase) VALUES('units','exercise','LIVE')");
            assertThrows(IllegalStateException.class,()->relay.receive(event.key(),signed));
            assertEquals(0,db.count("SELECT COUNT(*) FROM event_receipt"));
            assertEquals(0,db.count("SELECT COUNT(*) FROM index_work"));
            fail.set(false);
            assertTrue(relay.receive(event.key(),signed));
            assertTrue(relay.receive(event.key(),signed));
            assertEquals(1,db.count("SELECT COUNT(*) FROM event_receipt"));
            assertEquals(1,db.count("SELECT COUNT(*) FROM index_work"));
            verifyNoInteractions(es,sources);
            Map<String,Object> a=Map.of("id",71L,"version",3L,"visible",true);
            Map<String,Object> b=Map.of("id",72L,"version",3L,"visible",false);
            when(sources.current("units",708L)).thenAnswer(invocation->{
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                return new SearchSources.Batch(708,1,List.of(a,b));
            });
            var calls=new AtomicInteger();
            when(es.bulk(eq("exercise"),anyList())).thenAnswer(invocation->{
                assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                List<Map<String,Object>> docs=invocation.getArgument(1);
                return switch(calls.incrementAndGet()){
                    case 1 -> throw ElasticIndex.unavailable();
                    case 2 -> {assertEquals(List.of(a,b),docs);yield List.of(a);}
                    case 3 -> {
                        assertEquals(List.of(b),docs);
                        // Simulate a lost acknowledgement and another worker taking over.
                        jdbc.update("UPDATE index_work SET token=token+1");
                        yield docs;
                    }
                    default -> {assertEquals(List.of(b),docs);yield docs;}
                };
            });
            catalog.dispatch();
            assertEquals(1,db.count("SELECT failures FROM index_work"));
            assertEquals(0,db.count("SELECT COUNT(*) FROM index_checkpoint"));
            jdbc.update("UPDATE index_work SET available_at=clock_timestamp()-interval '1 second'");
            catalog.dispatch();
            assertEquals(2,db.count("SELECT failures FROM index_work"));
            assertEquals(71,db.count("SELECT object_id FROM index_checkpoint"));
            jdbc.update("UPDATE index_work SET available_at=clock_timestamp()-interval '1 second'");
            catalog.dispatch();
            assertEquals(1,db.count("SELECT COUNT(*) FROM index_checkpoint"));
            assertEquals(1,db.count("SELECT COUNT(*) FROM index_work"));
            jdbc.update("UPDATE index_work SET available_at=clock_timestamp()-interval '1 second'");
            new IndexCatalog(lease,tx,es,db,sources,json).dispatch();
            assertEquals(0,db.count("SELECT COUNT(*) FROM index_work"));
            assertEquals(2,db.count("SELECT COUNT(*) FROM index_checkpoint WHERE version=3"));
            assertEquals(1,db.count("SELECT COUNT(*) FROM index_checkpoint WHERE NOT visible"));
            assertTrue(relay.receive(event.key(),signed));
            assertEquals(0,db.count("SELECT COUNT(*) FROM index_work"));
            assertEquals(4,calls.get());
        }
    }
}
