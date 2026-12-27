package com.enjoyrent.infrastructure.checkpoint;

import com.enjoyrent.common.business.BusinessStore.Row;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VersionDigestTest {
    private Row row(long id,long version) {
        return new Row(Map.of("object_id", id, "version", version));
    }

    @Test void independentOfPageSizeAndSensitiveToTheOwnerOfEachVersion() {
        var all=List.of(row(1,1),row(3,4),row(5,0));
        var one=VersionDigest.measure(after -> after==0 ? all : List.of());
        var pages=VersionDigest.measure(after -> all.stream().filter(r -> r.number("object_id")>after).limit(1).toList());
        var swap=VersionDigest.measure(after -> after==0 ? List.of(row(1,4),row(3,1),row(5,0)) : List.of());
        assertEquals(3,one.count());
        assertEquals(one,pages);
        assertNotEquals(one,swap);
    }

    @Test void rejectRepeatedKeysOutOfOrderPagesAndInvalidVersions() {
        assertThrows(IllegalStateException.class,() -> VersionDigest.measure(a -> List.of(row(1,1))));
        assertThrows(IllegalStateException.class,() -> VersionDigest.measure(a -> List.of(row(2,2),row(1,1))));
        assertThrows(IllegalStateException.class,() -> VersionDigest.measure(a -> List.of(row(1,-1))));
        assertThrows(IllegalStateException.class,() -> VersionDigest.measure(a -> List.of(row(0,1))));
    }
}
