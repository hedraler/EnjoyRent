package com.enjoyrent.rpc;

import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RpcLoopbackTest {
    @Test void keepPreviousDefaultAndRestrictSelection() {
        assertSame(RpcLoopback.IPV6, RpcLoopback.parse(null));
        assertSame(RpcLoopback.IPV6, RpcLoopback.parse("ipv6"));
        assertSame(RpcLoopback.IPV4, RpcLoopback.parse("ipv4"));
        for (String bad : List.of("", "IPv4", "0.0.0.0", "::", "localhost", "127.0.0.1", "http://example.invalid"))
            assertThrows(IllegalArgumentException.class, () -> RpcLoopback.parse(bad));
    }

    @Test void literalsAreExactlyOneLoopbackAddressPerMode() throws Exception {
        for (var family : RpcLoopback.values()) {
            var address = InetAddress.getByName(family.bind());
            assertTrue(address.isLoopbackAddress());
            assertFalse(address.isAnyLocalAddress());
            assertEquals(address, InetAddress.getByName(family.authority()));
            assertEquals(family == RpcLoopback.IPV4 ? 4 : 16, address.getAddress().length);
        }
    }

    @Test void environmentStillOwnsPortValidation() {
        assertEquals(25100, TripleServer.port("dev", 24100));
        assertEquals(25605, TripleServer.port("exercise", 24605));
        assertThrows(IllegalArgumentException.class, () -> TripleServer.port("dev", 24605));
        assertThrows(IllegalArgumentException.class, () -> TripleServer.port("exercise", 24100));
    }
}
