package com.enjoyrent.transport;

import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.enjoyrent.transport.Display.*;

class SearchContractTest {
    @Test void rejectsMissingOrRepeatedIdsAndInvalidRanges(){
        var version=new VersionedPost(1,2);
        var row=List.of(version);
        assertThrows(IllegalArgumentException.class,()->new VersionedPost(0,1));
        assertThrows(IllegalArgumentException.class,()->new VersionedPost(5,-1));
        assertThrows(IllegalArgumentException.class,()->new PostWindow(null,0,1));
        assertThrows(IllegalArgumentException.class,()->new PostWindow(List.of(),0,1));
        assertThrows(IllegalArgumentException.class,()->new PostWindow(List.of(version,new VersionedPost(1,3)),0,1));
        assertThrows(IllegalArgumentException.class,()->new PostWindow(row,-1,2));
        assertThrows(IllegalArgumentException.class,()->new PostWindow(row,500001,2));
        assertThrows(IllegalArgumentException.class,()->new PostWindow(row,0,51));
        assertThrows(IllegalArgumentException.class,()->new PostWindow(row,0,-1));
    }
    @Test void acceptsBoundedCountOnlyTailAndRetainsCandidateOrder(){
        var items=new ArrayList<>(LongStream.rangeClosed(1,PostWindow.MAX_CANDIDATES)
                .mapToObj(id->new VersionedPost(id,id)).toList());
        Collections.reverse(items);
        var request=new PostWindow(items,500000,0);
        items.add(new VersionedPost(99999,1));
        assertEquals(PostWindow.MAX_CANDIDATES,request.candidates().size());
        assertEquals(PostWindow.MAX_CANDIDATES,request.candidates().getFirst().id());
        assertThrows(IllegalArgumentException.class,()->new PostWindow(items,0,1));
    }
}
