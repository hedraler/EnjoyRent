package com.enjoyrent.transport;

import com.enjoyrent.transport.Inventory.*;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnitPageTest {
    private Listing home(long id,Long... units) {
        return new Listing(id,99,2L,3,1,false,"ROOM",null,List.of(units),List.of(),Instant.EPOCH);
    }
    @Test void acceptsOfflineRowsAndOnlyPartOfAHomeAtAPageBoundary(){
        assertEquals(List.of(2L,3L),new UnitPage(List.of(2L,3L),
                List.of(home(1,1L,2L),home(2,3L,4L))).ids());
        assertTrue(new UnitPage(List.of(),List.of()).homes().isEmpty());
    }
    @Test void rejectsDuplicateIncompleteAndUnorderedPages(){
        var ids=List.of(1L,2L);
        assertThrows(IllegalArgumentException.class,()->new UnitPage(ids,List.of(home(1,2L))));
        assertThrows(IllegalArgumentException.class,()->new UnitPage(ids,List.of(home(1,1L),home(2,1L,2L))));
        assertThrows(IllegalArgumentException.class,()->new UnitPage(ids,List.of(home(1,1L),home(1,2L))));
        assertThrows(IllegalArgumentException.class,()->new UnitPage(ids,List.of(home(1,1L,2L),home(2,3L))));
        assertThrows(IllegalArgumentException.class,()->new UnitPage(ids.reversed(),List.of(home(1,1L,2L))));
        assertThrows(IllegalArgumentException.class,()->new UnitPage(List.of(1L,1L),List.of(home(1,1L))));
        assertThrows(IllegalArgumentException.class,()->new UnitPage(LongStream.range(1,252).boxed().toList(),List.of()));
    }
}
