package com.enjoyrent.search;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.infrastructure.checkpoint.VersionDigest;
import com.enjoyrent.transport.Display.IndexBoundary;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IndexBoundaryTest {
    private final SearchSources source=mock(SearchSources.class);
    private final BusinessStore db=mock(BusinessStore.class);
    private final ElasticIndex es=mock(ElasticIndex.class);
    private final TransactionTemplate tx=new TransactionTemplate(mock(PlatformTransactionManager.class));
    private final IndexCatalog catalog=new IndexCatalog(mock(com.enjoyrent.infrastructure.worker.WorkerLease.class),tx,es,db,source,new ObjectMapper());

    private List<Row> rows(long version) {
        return List.of(new Row(Map.of("object_id", 14L, "version", version)));
    }

    private IndexBoundary boundary(long position,long version){
        return new IndexBoundary(position, VersionDigest.measure(after -> after==0 ? rows(version) : List.of()));
    }

    @BeforeEach void resumedGeneration(){
        when(db.one(contains("phase IN"),eq("posts"))).thenReturn(new Row(Map.of("generation","new")));
        when(db.count(startsWith("SELECT COUNT(*) FROM index_generation"),eq("posts"),eq("new"))).thenReturn(1L);
        when(db.count(startsWith("SELECT COUNT(*) FROM index_checkpoint"),eq("new"))).thenReturn(1L);
        when(es.count("new")).thenReturn(1L);
        when(source.page("posts",0L,200)).thenReturn(new SearchSources.Batch(0,0,List.of()));
        when(db.list(startsWith("SELECT object_id,version FROM"),eq("new"),eq(0L))).thenReturn(rows(1));
    }

    @Test void recheckEarlierVersionBeforeSwitchEvenIfPositionAndCountAreUnchanged(){
        when(source.boundary("posts")).thenReturn(boundary(17,1),boundary(17,2),boundary(17,2));
        when(db.list(startsWith("SELECT object_id,version FROM"),eq("new"),eq(0L))).thenReturn(rows(1)).thenReturn(rows(2));
        assertEquals("new",catalog.rebuild("posts"));
        var order=inOrder(es,source);
        order.verify(source).boundary("posts");
        order.verify(es).refresh("new");
        order.verify(source).boundary("posts");
        order.verify(es).refresh("new");
        order.verify(source).boundary("posts");
        order.verify(es).activate("posts","new");
        verify(db).update(contains("cursor_id=0"),eq("new"));
    }

    @Test void keepOldAliasAndCheckpointIfWritersDoNotConverge(){
        when(source.boundary("posts")).thenReturn(boundary(22,2));
        assertThrows(ResponseStatusException.class,()->catalog.rebuild("posts"));
        verify(es,never()).activate(anyString(),anyString());
        verify(db,times(3)).update(contains("cursor_id=0"),eq("new"));
    }

    @Test void rejectRegressedSourcePositionEvenWithIdenticalVersions(){
        when(source.boundary("posts")).thenReturn(boundary(20,1),boundary(10,1));
        assertThrows(IllegalStateException.class,()->catalog.rebuild("posts"));
        verify(es,never()).activate(anyString(),anyString());
    }
}
