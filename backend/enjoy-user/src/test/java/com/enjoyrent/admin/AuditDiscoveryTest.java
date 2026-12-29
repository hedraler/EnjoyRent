package com.enjoyrent.admin;

import java.io.IOException;
import java.util.List;
import java.util.Properties;
import org.springframework.util.StringUtils;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AuditDiscoveryTest {
    @Test void preconnectCoversEveryRemoteSourceExactlyOnce() throws IOException {
        var settings = new Properties();
        try (var in = AuditController.class.getResourceAsStream("/application.properties")) {
            assertNotNull(in);
            settings.load(in);
        }
        var peers = List.of(StringUtils.commaDelimitedListToStringArray(
                settings.getProperty("ms.rpc.preconnect")));
        assertEquals(Set.copyOf(AuditController.REMOTE), Set.copyOf(peers));
        assertEquals(AuditController.REMOTE.size(), peers.size());
        assertFalse(peers.contains("user"));
    }
}
