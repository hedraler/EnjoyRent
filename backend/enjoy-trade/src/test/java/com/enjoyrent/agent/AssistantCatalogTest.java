package com.enjoyrent.agent;

import com.enjoyrent.booking.service.TradeDirectory;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssistantCatalogTest {
    private final TradeDirectory directory=mock(TradeDirectory.class);
    private final AssistantCatalog catalog=new AssistantCatalog(directory,new ObjectMapper());
    private final BusinessActor visitor=new BusinessActor(10,Set.of("ROLE_TENANT"));
    private static final String DOC="""
        {"input":{"title":"房","city":"沪","district":"区","community":"小区"},
        "units":[{"id":1,"name":"一","area":10,"monthlyRentFen":90000,"details":{}},
                 {"id":2,"name":"二","area":12,"monthlyRentFen":99000,"details":{}}]}
        """;
    private void stub(UnitPage page){
        when(directory.inventory(eq("unit-page"),any(Display.Page.class),eq(UnitPage.class))).thenReturn(page);
    }
    private void owner(long actor,Long verified){
        when(directory.call("user","/internal/users/owner",10L,PublicIdentity.Owner.class))
                .thenReturn(new PublicIdentity.Owner(actor,verified));
    }
    private UnitPage page(){
        var home=new Listing(3,11,15L,8,1,true,"ROOM",DOC,List.of(1L,2L),List.of(2L),Instant.EPOCH);
        return new UnitPage(List.of(1L,2L),List.of(home));
    }
    @Test void aPageUsesOnePropertyReadAndNeverListsARentedUnitOrAnOwnersOwnHome(){
        stub(page());
        owner(10,null);
        var result=catalog.inventory(0,visitor);
        assertEquals(List.of(1L),result.items().stream().map(AssistantCatalog.Unit::unitId).toList());
        assertNull(result.next());
        verify(directory).inventory("unit-page",new Display.Page(0,100),UnitPage.class);
        verify(directory).call("user","/internal/users/owner",10L,PublicIdentity.Owner.class);
        verifyNoMoreInteractions(directory);
        owner(10,15L);
        assertTrue(catalog.inventory(0,visitor).items().isEmpty());
        owner(11,null);
        assertThrows(IllegalStateException.class,()->catalog.inventory(0,visitor));
        assertThrows(IllegalStateException.class,()->catalog.inventory(1,visitor));
    }
    private static Trust.Verified verified(long id) {
        return new Trust.Verified("gateway",new Trust.Identity(id,"","",List.of("TENANT"),Instant.MAX),
                "test-"+id,"","");
    }

    @Test void independentLookupsOverlapAndNeverShareCallerOrOwners() throws Exception {
        var waiting = new java.util.concurrent.CyclicBarrier(4);
        var sample = page().homes().toArray(Listing[]::new);
        when(directory.units(anyList())).thenAnswer(invocation -> {
            var id=Delegation.current().actor().id();
            assertEquals("test-"+id, Delegation.current().trace());
            waiting.await(4,java.util.concurrent.TimeUnit.SECONDS);
            return sample;
        });
        when(directory.call(eq("user"),eq("/internal/users/owner"),anyLong(),eq(PublicIdentity.Owner.class)))
            .thenAnswer(invocation -> {
                long id=invocation.getArgument(2);
                assertTrue(Thread.currentThread().isVirtual());
                assertEquals(verified(id),Delegation.current());
                waiting.await(4,java.util.concurrent.TimeUnit.SECONDS);
                return new PublicIdentity.Owner(id,id==10 ? Long.valueOf(15) : null);
            });
        try (var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var results=new java.util.ArrayList<java.util.concurrent.Future<AssistantCatalog.Check>>();
            for(long id:List.of(10L,12L))results.add(pool.submit(() -> {
                Delegation.start(verified(id));
                try {
                    var result=catalog.check(List.of(1L),new BusinessActor(id,visitor.roles()));
                    assertEquals(verified(id),Delegation.current());
                    return result.getFirst();
                } finally {
                    Delegation.finish();
                }
            }));
            assertNull(results.get(0).get().unit());
            assertEquals(1L,results.get(1).get().unit().unitId());
        }
    }

    @Test void ownershipMismatchOrFailureReturnsNoPartialInventory() {
        Delegation.start(verified(12));
        try {
            assertThrows(SecurityException.class,()->catalog.check(List.of(1L),visitor));
            verifyNoInteractions(directory);
            Delegation.start(verified(10));
            when(directory.units(anyList())).thenReturn(page().homes().toArray(Listing[]::new));
            owner(13,null);
            assertThrows(IllegalStateException.class,()->catalog.check(List.of(1L),visitor));
            when(directory.call("user","/internal/users/owner",10L,PublicIdentity.Owner.class))
                    .thenThrow(new SecurityException("controlled"));
            assertThrows(SecurityException.class,()->catalog.check(List.of(1L),visitor));
            assertEquals(verified(10),Delegation.current());
        } finally {
            Delegation.finish();
        }
    }

    @Test void aWithdrawnPageAdvancesAndAdminReceivesTombstonesOnly(){
        var ids=LongStream.rangeClosed(1,100).boxed().toList();
        var home=new Listing(3,11,15L,16,1,false,"ROOM",null,ids,List.of(),Instant.EPOCH);
        stub(new UnitPage(ids,List.of(home)));
        owner(10,null);
        var result=catalog.inventory(0,visitor);
        assertEquals(100L,result.next());
        assertTrue(result.items().isEmpty());
        assertThrows(ResponseStatusException.class,()->catalog.snapshot(0,visitor));
        var snapshot=catalog.snapshot(0,new BusinessActor(9,Set.of("ROLE_ADMIN")));
        assertEquals(100,snapshot.items().size());
        assertEquals(100L,snapshot.next());
        assertTrue(snapshot.items().stream().allMatch(c->c.unit()==null && c.revision()==16));
    }
}
