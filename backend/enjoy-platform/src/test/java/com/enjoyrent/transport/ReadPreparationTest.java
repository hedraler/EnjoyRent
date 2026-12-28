package com.enjoyrent.transport;

import com.enjoyrent.discovery.ServiceTargets;
import com.enjoyrent.rpc.v1.BusinessReads;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.dubbo.config.ReferenceConfig;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReadPreparationTest {
    private final ServiceDirectory identity=new ServiceDirectory("exercise","user",Path.of(".").toAbsolutePath());
    private final ServiceTargets targets=mock(ServiceTargets.class);
    private final ReadClient client=mock(ReadClient.class);
    private final ReadClient.Target peer=new ReadClient.Target(BusinessReads.class,25603);

    private ReadClient reader(String paths) {
        return new ReadClient(identity,mock(Trust.class),new ObjectMapper(),paths);
    }

    @Test void groupOnlyPermittedReadsByInterface(){
        try(var all=reader("*");var one=reader("/internal/portfolio");var none=reader("")){
            assertEquals(List.of("/internal/admin/events"),all.preparationPaths("promotion"));
            assertEquals(List.of("/internal/portfolio"),one.preparationPaths("promotion"));
            assertTrue(one.preparationPaths("wallet").isEmpty());
            assertTrue(none.preparationPaths("promotion").isEmpty());
            assertTrue(all.preparationPaths("agent").isEmpty());
        }
    }

    @Test void rejectUntrustedAddressRoleMethodAndDeployment(){
        try(var c=reader("/internal/portfolio")){
            assertThrows(SecurityException.class,()->c.prepare("promotion",URI.create("https://127.0.0.1:24603/internal/portfolio")));
            assertThrows(SecurityException.class,()->c.prepare("promotion",URI.create("http://127.0.0.2:24603/internal/portfolio")));
            assertThrows(SecurityException.class,()->c.prepare("wallet",URI.create("http://127.0.0.1:24605/internal/portfolio")));
            assertThrows(SecurityException.class,()->c.prepare("promotion",URI.create("http://127.0.0.1:24603/internal/attribution")));
            assertThrows(IllegalArgumentException.class,()->c.prepare("promotion",URI.create("http://127.0.0.1:24103/internal/portfolio")));
        }
    }

    @Test void noCrossEnvironmentOrStaticFallback(){
        var prod=new ServiceDirectory("prod","user",identity.keys());
        try(var p=new ReadPreparation(targets,client,prod,List.of("promotion"))){
            p.start();
            assertFalse(p.attempt("promotion"));
        }
        verifyNoInteractions(targets,client);
        try(var p=new ReadPreparation(targets,client,identity,List.of("promotion"))){
            p.start();
            assertFalse(p.attempt("promotion"));
        }
        verifyNoInteractions(client);
        verify(targets).dynamic("promotion");
        verifyNoMoreInteractions(targets);
    }

    @Test void neverDispatchBusinessDataOrCacheFailedDiscovery(){
        when(targets.dynamic("promotion")).thenReturn(true);
        when(client.preparationPaths("promotion")).thenReturn(List.of("/internal/portfolio"));
        var host=new DefaultServiceInstance("p","enjoy-promotion","127.0.0.1",24603,false);
        when(targets.instances("enjoy-promotion")).thenThrow(new IllegalStateException())
            .thenReturn(List.of()).thenReturn(List.of(host));
        try(var p=new ReadPreparation(targets,client,identity,List.of("promotion","promotion"))){
            assertFalse(p.attempt("wallet"));
            assertFalse(p.attempt("promotion"));
            assertFalse(p.attempt("promotion"));
            assertTrue(p.attempt("promotion"));
            verify(client).prepare("promotion",URI.create("http://127.0.0.1:24603/internal/portfolio"));
            verify(client,atLeastOnce()).preparationPaths("promotion");
            verifyNoMoreInteractions(client);
        }
    }

    @Test void createOneIdleReferenceAndNoLease(){
        var refs=new ConcurrentHashMap<ReadClient.Target,ReadClient.Channel>();
        var closing=new AtomicBoolean();
        var idle=mock(ReferenceConfig.class);
        ReadClient.prepare(refs,closing,peer,k->idle);
        ReadClient.prepare(refs,closing,peer,k->fail("second factory call"));
        assertSame(idle,refs.get(peer).ref);
        assertEquals(0,refs.get(peer).users);
        verifyNoInteractions(idle);
        closing.set(true);
        ReadClient.prepare(refs,closing,new ReadClient.Target(BusinessReads.class,25604),k->fail("factory after close"));
    }

    @Test void losingCandidateCannotRemoveARealReference(){
        var refs=new ConcurrentHashMap<ReadClient.Target,ReadClient.Channel>();
        var closing=new AtomicBoolean();
        var idle=mock(ReferenceConfig.class);
        var live=mock(ReferenceConfig.class);
        ReadClient.prepare(refs,closing,peer,k->{
            refs.put(k,new ReadClient.Channel(live).borrow());
            return idle;
        });
        assertSame(live,refs.get(peer).ref);
        assertEquals(1,refs.get(peer).users);
        verify(idle).destroy();
        verifyNoInteractions(live);
    }

    @Test void stopDuringConstructionClosesUnpublishedReference(){
        var refs=new ConcurrentHashMap<ReadClient.Target,ReadClient.Channel>();
        var closing=new AtomicBoolean();
        var ref=mock(ReferenceConfig.class);
        ReadClient.prepare(refs,closing,peer,k->{closing.set(true);return ref;});
        verify(ref).destroy();
        assertTrue(refs.isEmpty());
    }

    @Test void oneCancellableStartupWorkerAndNoLateReference() throws Exception {
        var entered=new CountDownLatch(1);
        var stopped=new CountDownLatch(1);
        var gate=new CountDownLatch(1);
        when(targets.dynamic("promotion")).thenReturn(true);
        when(client.preparationPaths("promotion")).thenReturn(List.of("/internal/portfolio"));
        when(targets.instances("enjoy-promotion")).thenAnswer(x->{
            entered.countDown();
            try {gate.await(15,TimeUnit.SECONDS);}
            catch(InterruptedException expected){Thread.currentThread().interrupt();stopped.countDown();}
            return List.of(new DefaultServiceInstance("p","enjoy-promotion","127.0.0.1",24603,false));
        });
        var p=new ReadPreparation(targets,client,identity,List.of("promotion"));
        try {
            p.start();
            p.start();
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            p.close();
            p.start();
            assertTrue(stopped.await(5,TimeUnit.SECONDS));
        } finally {p.close();gate.countDown();}
        verify(targets).instances("enjoy-promotion");
        verify(client,never()).prepare(any(),any());
    }

    @Test void selectBothSpecializedAndGeneralInterfacesForOwnerReads(){
        var trade=new ServiceDirectory("dev","trade",identity.keys());
        try(var c=new ReadClient(trade,mock(Trust.class),new ObjectMapper(),"*")){
            for(String service:List.of("property","wallet","promotion")){
                var paths=c.preparationPaths(service);
                assertEquals(2,paths.size());
                assertEquals(1,paths.stream().filter(p->ReadRoutes.ALL.get(p).tag()==0).count());
                assertTrue(paths.stream().allMatch(p->c.handles(service,p)));
            }
        }
    }

    @Test void onlyConfiguredSearchPeersWithAllowedReadsCanConnect(){
        var search=new ServiceDirectory("exercise","search",identity.keys());
        when(targets.dynamic("property")).thenReturn(true);
        when(targets.dynamic("promotion")).thenReturn(true);
        try(var c=readerForSearch(search);
            var p=new ReadPreparation(targets,c,search,List.of("property","promotion"))){
            assertEquals(List.of("/internal/inventory/homes"),c.preparationPaths("property"));
            assertFalse(p.attempt("promotion"));
            assertFalse(p.attempt("property"));
            verify(targets).instances("enjoy-property");
            verify(targets,never()).instances("enjoy-promotion");
        }
    }

    private static ReadClient readerForSearch(ServiceDirectory search){
        return new ReadClient(search,mock(Trust.class),new ObjectMapper(),"/internal/inventory/homes");
    }
}
