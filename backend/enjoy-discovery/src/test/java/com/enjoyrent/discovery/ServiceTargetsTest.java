package com.enjoyrent.discovery;

import com.enjoyrent.transport.ServiceDirectory;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ServiceTargetsTest {
    private final ServiceDirectory here = new ServiceDirectory("test","gateway",Path.of(".").toAbsolutePath());
    private final DiscoveryClient client = mock(DiscoveryClient.class);
    private final DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
    ServiceTargetsTest() { factory.registerSingleton("client",client); }
    private ServiceTargets targets(String services) {
        return new ServiceTargets(here, factory.getBeanProvider(DiscoveryClient.class),
                services, "10.2.0.0/16,127.0.0.1/32", "");
    }
    private DefaultServiceInstance instance(String host, String env, String role) {
        var instance=new DefaultServiceInstance(host,"enjoy-search",host,24107,false);
        instance.getMetadata().putAll(Map.of("ms-env",env,"ms-role",role));
        return instance;
    }

    @Test void rejectsCrossEnvironmentMalformedAndUntrustedInstances() {
        var writer=instance("10.2.0.4","test","writer");
        when(client.getInstances("enjoy-search")).thenReturn(List.of(
                writer,writer,instance("10.2.0.5","test","reader"),
                instance("10.2.0.6","prod","writer"),instance("10.2.0.7","test","unknown"),
                instance("10.02.0.1","test","reader"),instance("10.3.0.4","test","writer"),
                instance("example.com","test","reader")));
        var targets=targets("search");
        assertEquals(2,targets.probes("search").size());
        assertEquals("10.2.0.4",targets.instances(ServiceTargets.WRITER).getFirst().getHost());
        assertTrue(targets.instances("enjoy-wallet").isEmpty());
        assertEquals("lb://enjoy-search-writer",targets.route("search","/api/admin/search/posts/rebuild"));
        assertEquals("lb://enjoy-search",targets.route("search","/api/posts"));
        assertEquals("lb://enjoy-search",targets.route("search","/api/rent-assistant/vector-candidates"));
        assertEquals("lb://enjoy-search-writer",targets.route("search","/internal/admin/events"));
        assertEquals("enjoy-property", ServiceTargets.pool("property","/internal/admin/events"));
        assertEquals("ws://127.0.0.1:24206",targets.route("message","/ws/conversations"));
        assertEquals("lb:ws://enjoy-message",targets("*").route("message","/ws/conversations"));
    }

    @Test void ambiguousOrMissingWriterCannotHandleAdministration() {
        var targets=targets("search");
        when(client.getInstances("enjoy-search")).thenReturn(List.of(instance("10.2.0.1","test","writer"),
                instance("10.2.0.2","test","writer")));
        assertEquals(2,targets.probes("search").size());
        assertTrue(targets.instances(ServiceTargets.WRITER).isEmpty());
        when(client.getInstances("enjoy-search")).thenReturn(List.of(instance("10.2.0.3","test","reader")));
        assertEquals(1,targets.probes("search").size());
        assertTrue(targets.instances(ServiceTargets.WRITER).isEmpty());
        when(client.getInstances("enjoy-search")).thenReturn(List.of());
        assertTrue(targets.probes("search").isEmpty());
        assertThrows(IllegalArgumentException.class,()->targets("worker"));
    }

    private static DefaultServiceInstance agent(int port, String role, String env, boolean secure) {
        var i = new DefaultServiceInstance("id-" + port, "enjoy-agent", "127.0.0.1", port, secure);
        i.getMetadata().putAll(Map.of("ms-env", env, "ms-role", role, "ms-api", "agent-v1"));
        return i;
    }

    @Test void fullApplicationOnlyAndNoFallbackWhenInstancesDisappear() {
        var t = new ServiceTargets(here, factory.getBeanProvider(DiscoveryClient.class),
                "*", "127.0.0.1/32", "http://127.0.0.1:24208");
        assertEquals("lb://enjoy-agent", t.route("agent", "/api/agent/v1/sessions/{sid}/runs"));
        assertTrue(targets("agent").dynamic("agent"));
        assertEquals("http://127.0.0.1:24208", targets("").route("agent", "/api/agent/v1/health"));
        var first = agent(37191,"multi-agent","test",false);
        var second = agent(49523,"multi-agent","test",false);
        var old = agent(42000,"multi-agent","test",false);
        old.getMetadata().remove("ms-api");
        when(client.getInstances("enjoy-agent")).thenReturn(List.of(
            old, first, first, second, agent(30900,"search","test",false),
            agent(31000,"multi-agent","dev",false), agent(22,"multi-agent","test",false)));
        assertEquals(List.of(37191,49523),t.probes("agent").stream().map(java.net.URI::getPort).toList());
        when(client.getInstances("enjoy-agent")).thenReturn(List.of());
        assertTrue(t.probes("agent").isEmpty());
        assertEquals("lb://enjoy-agent",t.route("agent","/api/agent/v1/health"));
    }

    @Test void productionAgentDiscoveryRequiresVerifiedSecureEndpoints() {
        var prod = new ServiceDirectory("prod","gateway",here.keys());
        var t = new ServiceTargets(prod, factory.getBeanProvider(DiscoveryClient.class),
                "*", "127.0.0.1/32", "");
        when(client.getInstances("enjoy-agent")).thenReturn(List.of(
                agent(32100,"multi-agent","prod",false),agent(32101,"multi-agent","prod",true)));
        assertEquals(List.of(java.net.URI.create("https://127.0.0.1:32101")),t.probes("agent"));
    }

    @Test void productionRequiresExplicitSecureOrigins() {
        var prod=new ServiceDirectory("prod","gateway",here.keys());
        assertThrows(IllegalArgumentException.class,()->new ServiceTargets(prod,factory.getBeanProvider(
                DiscoveryClient.class),"search","10.2.0.0/16",""));
        var targets=new ServiceTargets(prod,factory.getBeanProvider(DiscoveryClient.class),
                "*","10.2.0.0/16","https://agent.internal");
        when(client.getInstances("enjoy-search")).thenReturn(List.of(instance("10.2.0.1","prod","writer")));
        assertTrue(targets.probes("search").isEmpty());
        assertThrows(IllegalArgumentException.class,()->Ipv4Network.parse("0.0.0.0/0"));
    }
}
