package com.enjoyrent.promotion;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.transport.*;
import java.util.*;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ListingsVisibilityTest {
    private final BusinessStore db=mock(BusinessStore.class);
    private final InternalClient rpc=mock(InternalClient.class);
    private final Listings listings=new Listings(db,null,rpc,null,null);

    private static BusinessStore.Row row(long post,long home){
        return new BusinessStore.Row(Map.of("id",post,"home",home,"home_version",5L));
    }
    @Test void duplicateHomesAcrossBatchesAreCheckedOnceAndNeverReusedForAnotherRequest(){
        var ids=LongStream.rangeClosed(1,1002).boxed().toList();
        when(db.list(anyString(),any(Object[].class))).thenReturn(
                List.of(row(1,4),row(3,7),row(4,9),new BusinessStore.Row(Map.of("id",5L))),
                List.of(row(1001,4),row(1002,4)),List.of(row(1,4)));
        when(rpc.call(eq("property"),eq("/internal/homes/visibility"),any(),eq(long[][].class)))
                .thenReturn(new long[][]{{4,5},{7,6}},new long[][]{});
        assertEquals(Map.of(1L,4L,1001L,4L,1002L,4L,5L,0L),listings.verifiedPostHomes(ids));
        verify(rpc,times(1)).call(eq("property"),eq("/internal/homes/visibility"),
                argThat((Display.Keys k)->k.ids().size()==3 && k.ids().containsAll(List.of(4L,7L,9L))),eq(long[][].class));
        assertTrue(listings.validPosts(List.of(1L)).isEmpty());
        verify(rpc).call("property","/internal/homes/visibility",new Display.Keys(List.of(4L)),long[][].class);
    }
    @Test void singleWindowSplitsByHomeCountAndRejectsMissingVisibility(){
        var ids=LongStream.rangeClosed(1,501).boxed().toList();
        when(db.list(anyString(),any(Object[].class))).thenReturn(ids.stream().map(id->row(id,id)).toList());
        when(rpc.call(eq("property"),eq("/internal/homes/visibility"),any(),eq(long[][].class)))
                .thenReturn(new long[0][]);
        assertTrue(listings.verifiedPostHomes(ids).isEmpty());
        verify(rpc,times(2)).call(eq("property"),eq("/internal/homes/visibility"),any(),eq(long[][].class));
    }
}
