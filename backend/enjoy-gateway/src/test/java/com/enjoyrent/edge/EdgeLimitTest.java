package com.enjoyrent.edge;

import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EdgeLimitTest {
    private final EdgeLimit limit=new EdgeLimit("10.0.0.0/8",500,120);
    private final InetSocketAddress proxy=new InetSocketAddress("10.0.0.1",443);

    @Test void ignoreSpoofedAndMalformedAddresses() {
        assertEquals("192.0.2.1",limit.client(new InetSocketAddress("192.0.2.1",3333),List.of("127.0.0.1")));
        assertEquals("192.0.2.1",limit.client(proxy,List.of("127.0.0.1, 192.0.2.1, 10.0.1.2")));
        assertNull(limit.client(proxy,List.of("localhost")));
        assertNull(limit.client(proxy,List.of("127.1")));
        assertNull(limit.client(proxy,List.of("192.0.2.1","1.2.3.4")));
        assertNull(limit.client(proxy,null));
        assertNull(limit.client(null,null));
    }
    @Test void sharedProxyDoesNotMergeAccountsOrRoutes() {
        assertEquals("192.0.2.42",limit.client(proxy,List.of("192.0.2.42")));
        assertEquals("192.0.2.43",limit.client(proxy,List.of("192.0.2.43")));
        var low = new EdgeLimit("",1,1);
        assertTrue(low.allowAccount(1,"search"));
        boolean refused=false;
        for(int i=0;i<5;i++) refused |= !low.allowAccount(1,"search");
        assertTrue(refused);
        assertTrue(low.allowAccount(2,"search"));
        assertTrue(low.allowAccount(1,"user"));
    }
}
