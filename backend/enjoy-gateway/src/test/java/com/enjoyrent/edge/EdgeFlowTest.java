package com.enjoyrent.edge;

import com.alibaba.csp.sentinel.adapter.gateway.sc.SentinelGatewayFilter;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EdgeFlowTest {
    @Test void commuteIsDelegatedPostOnlyAndRateLimited() {
        var limits=new EdgeFlow(new SentinelGatewayFilter(),100,15,7,40);
        for(var path:java.util.List.of("/api/rent-assistant/destinations/resolve","/api/rent-assistant/commutes/estimate")){
            assertTrue(com.enjoyrent.transport.Trust.agentQuery("POST",path));
            assertFalse(com.enjoyrent.transport.Trust.agentQuery("GET",path));
            assertFalse(com.enjoyrent.transport.Trust.agentQuery("POST",path+"/extra"));
            assertEquals(8,limits.rules(Map.of("promotion-1",path)).iterator().next().getCount());
        }
    }
    @Test void chargesEachConcreteRouteInItsOwnClass() {
        var filter=new SentinelGatewayFilter();
        var limits=new EdgeFlow(filter,100,15,7,4);
        var rules=limits.rules(Map.of("search-11","/api/rent-assistant/vector-candidates",
                "search-15","/api/properties","agent-22","/api/agent/v1/sessions","trade-17","/api/orders"));
        assertEquals(Map.of("search-11",7,"search-15",15,"agent-22",4,"trade-17",100),
                rules.stream().collect(Collectors.toMap(r->r.getResource(),r->(int)r.getCount())));
        assertThrows(IllegalArgumentException.class,()->new EdgeFlow(filter,100,15,0,4));
    }
}
