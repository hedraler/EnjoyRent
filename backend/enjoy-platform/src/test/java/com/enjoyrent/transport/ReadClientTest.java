package com.enjoyrent.transport;

import com.enjoyrent.rpc.TripleServer;
import org.apache.dubbo.config.ReferenceConfig;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReadClientTest {
    @Test void retireAllAndOnlyReferencesHoldingTheLostTransport() {
        var refs=new java.util.concurrent.ConcurrentHashMap<ReadClient.Target,ReadClient.Channel>();
        var failed=new ReadClient.Target(String.class,25605);
        var sibling=new ReadClient.Target(Integer.class,25605);
        var foreign=new ReadClient.Target(Integer.class,25604);
        var active=mock(ReferenceConfig.class);
        var idle=mock(ReferenceConfig.class);
        var unrelated=mock(ReferenceConfig.class);
        refs.put(failed,new ReadClient.Channel(active).borrow().borrow());
        refs.put(sibling,new ReadClient.Channel(idle));
        refs.put(foreign,new ReadClient.Channel(unrelated));
        ReadClient.retireEndpoint(refs,failed);
        assertEquals(2,refs.size());
        verify(idle).destroy();
        verifyNoInteractions(active,unrelated);
        assertThrows(ResponseStatusException.class,refs.get(failed)::borrow);
        refs.computeIfPresent(failed,(k,c)->c.release(true));
        verifyNoInteractions(active);
        refs.computeIfPresent(failed,(k,c)->c.release(false));
        verify(active,times(1)).destroy();
        assertFalse(refs.get(foreign).retired);
        assertEquals(1,refs.size());
    }
    @Test void deferRetirementUntilAllUsersAreDone() {
        var ref=mock(ReferenceConfig.class);
        var c=new ReadClient.Channel(ref);
        c.borrow(); c.borrow(); c.borrow();
        assertSame(c,c.release(true));
        assertThrows(ResponseStatusException.class,c::borrow);
        assertSame(c,c.release(false));
        verify(ref,never()).destroy();
        assertNull(c.release(false));
        verify(ref,times(1)).destroy();
        assertThrows(IllegalStateException.class,()->c.release(true));
    }
    @Test void reuseAndGracefulShutdown() {
        var ref=mock(ReferenceConfig.class);
        var c=new ReadClient.Channel(ref);
        for(int i=0;i<10;i++)assertSame(c,c.borrow().release(false));
        verifyNoInteractions(ref);
        assertNull(c.retire(true));
        verify(ref,times(1)).destroy();
    }
    @Test void registeredTargetMustBelongToCurrentEnvironment(){
        assertEquals(25605,TripleServer.port("exercise",24605));
        assertThrows(IllegalArgumentException.class,()->TripleServer.port("dev",24605));
        assertThrows(IllegalArgumentException.class,()->TripleServer.port("exercise",24105));
        assertThrows(IllegalArgumentException.class,()->TripleServer.port("prod",24105));
    }
    @Test void denyCrossServiceCallsAndUnknownMethods(){
        var r=ReadRoutes.ALL.get("/internal/workspace/homes");
        assertTrue(r.permits("trade","property"));
        assertFalse(r.permits("trade","promotion"));
        assertFalse(r.permits("agent","property"));
        assertThrows(SecurityException.class,()->ReadRoutes.lookup(999));
        assertEquals(37,ReadRoutes.ALL.size());
        assertNotEquals(ReadRoutes.scope(r,null),ReadRoutes.scope(ReadRoutes.ALL.get("/internal/workspace/budget"),null));
    }
    @Test void perTargetBudgetAndCircuitCanRecover(){
        var l=new ReadClient.Limit();
        assertTrue(l.slots.tryAcquire(12));
        assertFalse(l.slots.tryAcquire());
        l.slots.release(12);
        l.failure();l.failure();
        assertEquals(0,l.openUntil);
        l.failure();assertTrue(l.openUntil>System.nanoTime());
        l.success();assertEquals(0,l.openUntil);
    }
}
