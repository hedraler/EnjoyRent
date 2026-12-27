package com.enjoyrent.edge;

import com.enjoyrent.transport.ServiceDirectory;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class HealthCompatibilityTest {
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private Map<String,JsonNode> all() {
        var result=new HashMap<String,JsonNode>();
        for (String name:ServiceDirectory.NAMES) {
            if (name.equals("gateway") || name.equals("agent")) continue;
            result.put(name,JSON.readTree("""
                    {"status":"UP","components":{"db":{"status":"UP","details":{"diagnostic":"private"}},
                       "redis":{"status":"UP"},"cachePermit":{"status":"UP"}}}
                    """));
        }
        return result;
    }
    @Test void omitsDetailsAndAggregatesAllSeven() {
        var report=HealthCompatibility.report(all());
        assertEquals("UP",report.status());
        assertEquals(7,report.services().size());
        assertEquals(3,report.components().size());
        assertFalse(JSON.writeValueAsString(report).contains("private"));
    }
    @Test void missingReplyFailsClosed() {
        var input=all();
        input.remove("trade");
        var report=HealthCompatibility.report(input);
        assertEquals("DOWN",report.status());
        assertEquals("DOWN",report.services().get("trade").status());
        assertEquals("UP",report.services().get("user").status());
        assertTrue(report.components().values().stream().allMatch(s -> "DOWN".equals(s.status())));
    }
    @Test void missingPermitCannotBeOverruledByHealthyPeer() {
        var input=all();
        input.put("user",JSON.readTree("""
            {"status":"UP","components":{"db":{"status":"UP"},"redis":{"status":"UP"}}}
            """));
        var report=HealthCompatibility.report(input);
        assertEquals("DOWN",report.status());
        assertEquals("DOWN",report.components().get("cachePermit").status());
        assertEquals("UP",report.components().get("db").status());
        assertEquals("UP",report.components().get("redis").status());
    }
}
