package com.enjoyrent.discovery;

import com.enjoyrent.transport.ServiceDirectory;
import java.net.URI;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.stereotype.Component;

/** Keeps signed audiences independent of registry names. Never falls back across environments. */
@Component
public final class ServiceTargets {
    static final String WRITER = "enjoy-search-writer";
    private static final Set<String> BACKENDS = ServiceDirectory.NAMES.stream()
            .filter(n -> !"gateway".equals(n)).collect(Collectors.toUnmodifiableSet());
    private final ServiceDirectory directory;
    private final ObjectProvider<DiscoveryClient> registry;
    private final Set<String> dynamic;
    private final List<Ipv4Network> trusted;
    private final String agent;
    private final boolean prod;

    public ServiceTargets(ServiceDirectory directory, ObjectProvider<DiscoveryClient> registry,
            @Value("${ms.routing.targets:}") String targets,
            @Value("${ms.routing.networks:127.0.0.1/32}") String networks,
            @Value("${ms.routing.agent:}") String agent) {
        this.directory = directory;
        this.registry = registry;
        prod = directory.env().equals("prod");
        dynamic = targets.equals("*") ? BACKENDS : Arrays.stream(targets.split(","))
                .map(String::strip).filter(s -> !s.isBlank()).collect(Collectors.toUnmodifiableSet());
        if (!BACKENDS.containsAll(dynamic) || prod && !dynamic.equals(BACKENDS))
            throw new IllegalArgumentException("Invalid discovery targets for " + directory.env());
        trusted = Ipv4Network.parse(networks);
        if (!dynamic.isEmpty() && trusted.isEmpty())
            throw new IllegalArgumentException("Explicit registry networks required");
        if (dynamic("agent")) {
            // Discovery is authoritative, including an empty pool. Never fall back to a stale origin.
            this.agent = null;
        } else if (agent.isBlank()) {
            this.agent = directory.http("agent");
        } else {
            URI origin = URI.create(agent);
            if (origin.getHost() == null || origin.getUserInfo() != null || origin.getQuery() != null
                    || origin.getFragment() != null || !origin.getPath().isEmpty()
                    || !("https".equals(origin.getScheme()) || !prod && "http".equals(origin.getScheme())
                    && "127.0.0.1".equals(origin.getHost())))
                throw new IllegalArgumentException("Invalid Agent origin");
            this.agent = agent;
        }
    }

    public boolean dynamic(String service) { return dynamic.contains(service); }

    /** Search readers only serve public queries and the limited Agent recall projection.
     * Internal audit, projection updates and administration require the single writer. */
    public static String pool(String service, String path) {
        if ("search".equals(service) && (path.startsWith("/api/admin/search/") || path.startsWith("/internal/")))
            return WRITER;
        return "enjoy-" + service;
    }

    public String route(String service, String path) {
        if ("agent".equals(service) && !dynamic(service)) return Objects.requireNonNull(agent);
        if (!BACKENDS.contains(service)) throw new IllegalArgumentException("Unknown service");
        boolean ws = path.equals("/ws/conversations");
        if (!dynamic(service)) return ws ? "ws://127.0.0.1:" + directory.port(service) : directory.http(service);
        return (ws ? "lb:ws://" : "lb://") + pool(service,path);
    }

    /** One physical registration for search, two logical pools for queries and administration. */
    public List<ServiceInstance> instances(String pool) {
        boolean writer = WRITER.equals(pool);
        String id = writer ? "enjoy-search" : pool;
        if (id == null || !id.startsWith("enjoy-") || !dynamic(id.substring(6))) return List.of();
        var client = registry.getIfAvailable();
        if (client == null) return List.of();
        var distinct = new LinkedHashMap<String, ServiceInstance>();
        for (var instance : client.getInstances(id)) {
            var metadata = instance.getMetadata();
            if (metadata == null || !directory.env().equals(metadata.get("ms-env"))
                    || !id.equals(instance.getServiceId()) || !allowed(instance)) continue;
            // Do not route to an individual tool, worker or incompatible API version.
            if (id.equals("enjoy-agent") && (!"multi-agent".equals(metadata.get("ms-role"))
                    || !"agent-v1".equals(metadata.get("ms-api")) || instance.getPort() < 1024)) continue;
            if (id.equals("enjoy-search")) {
                String role = metadata.get("ms-role");
                if (!"writer".equals(role) && (writer || !"reader".equals(role))) continue;
            }
            var clean = new DefaultServiceInstance(instance.getInstanceId(), pool,
                    instance.getHost(), instance.getPort(), instance.isSecure());
            distinct.put(clean.getUri().toString(), clean);
        }
        if (writer && distinct.size() != 1) return List.of();
        return List.copyOf(distinct.values());
    }

    public boolean allowed(ServiceInstance instance) {
        return instance.getPort() > 0 && instance.getPort() <= 65535 && (!prod || instance.isSecure())
                && Ipv4Network.contains(trusted, instance.getHost());
    }

    public List<URI> probes(String service) {
        if (!BACKENDS.contains(service)) throw new IllegalArgumentException("Unknown service");
        if (!dynamic(service)) return List.of(URI.create(directory.http(service)));
        return instances("enjoy-" + service).stream().map(ServiceInstance::getUri).toList();
    }
}
