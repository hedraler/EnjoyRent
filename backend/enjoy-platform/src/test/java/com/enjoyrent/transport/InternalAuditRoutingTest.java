package com.enjoyrent.transport;

import com.enjoyrent.discovery.ServiceTargets;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InternalAuditRoutingTest {
    @Test void searchAuditOnlyUsesTheWriterEvenIfAReaderIsAvailable() {
        var targets=mock(ServiceTargets.class);
        var lb=mock(LoadBalancerClient.class);
        var writer=new DefaultServiceInstance("w","enjoy-search-writer","127.0.0.1",24607,false);
        when(targets.dynamic("search")).thenReturn(true);
        when(targets.allowed(writer)).thenReturn(true);
        when(lb.choose("enjoy-search-writer")).thenReturn(writer).thenReturn(null);
        var client=new InternalClient(targets,lb,null,null);
        String path="/internal/admin/events";
        assertEquals(URI.create("http://127.0.0.1:24607"+path),client.endpoint("search",path));
        var error=assertThrows(ResponseStatusException.class,()->client.endpoint("search",path));
        assertEquals(503,error.getStatusCode().value());
        verify(lb,times(2)).choose("enjoy-search-writer");
        verifyNoMoreInteractions(lb);
    }
}
