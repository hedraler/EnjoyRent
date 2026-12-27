package com.enjoyrent.edge;

import com.enjoyrent.transport.ServiceDirectory;
import java.time.Duration;
import com.enjoyrent.discovery.ServiceTargets;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import reactor.core.scheduler.Schedulers;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 兼容原存活和基础设施检查。网关的存活不取决于下游，探针不转发来访头。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
final class HealthCompatibility implements WebFilter {
    private static final List<String> CHECKS = List.of("db", "redis", "cachePermit");
    private final ObjectMapper mapper;
    private final Mono<Report> infrastructure;

    record Status(String status) {}
    record Report(String status, Map<String, Status> components, Map<String, Status> services) {}

    HealthCompatibility(ServiceTargets targets, ObjectMapper mapper, MeterRegistry registry) {
        this.mapper = mapper;
        WebClient client = WebClient.create();
        var services = ServiceDirectory.NAMES.stream()
                .filter(name -> !name.equals("agent") && !name.equals("gateway")).toList();
        // 同一时刻的运维轮询共用一次探测。结果永远不用于业务放行或主节点授权。
        var available = new TreeMap<String,AtomicInteger>();
        var unknown = new TreeMap<String,AtomicInteger>();
        for (String name : services) {
            available.put(name, gauge(registry,name,"up"));
            unknown.put(name, gauge(registry,name,"unavailable"));
        }
        var writer = gauge(registry, "search", "writer");
        infrastructure = Flux.fromIterable(services)
                .flatMap(name -> Mono.fromCallable(() -> new Pool(targets.probes(name),
                                name.equals("search") && targets.dynamic(name)
                                        ? targets.instances("enjoy-search-writer").stream().map(i->i.getUri()).toList()
                                        : List.of()))
                        .subscribeOn(Schedulers.boundedElastic()).timeout(Duration.ofMillis(800))
                        .onErrorReturn(new Pool(List.of(),List.of()))
                        .flatMap(pool -> Flux.fromIterable(pool.instances())
                                .flatMap(uri -> client.get().uri(uri.resolve("/actuator/health/infra"))
                                        .retrieve().bodyToMono(JsonNode.class)
                                        .timeout(Duration.ofSeconds(2))
                                        .onErrorResume(error -> Mono.empty())
                                        .defaultIfEmpty(mapper.createObjectNode())
                                        .map(data -> Map.entry(uri,data)), 4)
                                .collectMap(Map.Entry::getKey, Map.Entry::getValue)
                                .timeout(Duration.ofSeconds(3),Mono.just(Map.of()))
                                .map(responses -> {
                                    int up=(int)responses.values().stream().filter(HealthCompatibility::healthy).count();
                                    available.get(name).set(up);
                                    unknown.get(name).set(pool.instances().isEmpty() ? -1 : pool.instances().size() - up);
                                    if(name.equals("search")) writer.set(!targets.dynamic(name) ? up :
                                            (int)pool.writers().stream().filter(uri -> healthy(responses.get(uri))).count());
                                    JsonNode data=responses.values().stream().filter(HealthCompatibility::healthy)
                                            .findFirst().orElseGet(() -> responses.values().stream()
                                                    .findFirst().orElseGet(mapper::createObjectNode));
                                    return Map.entry(name,data);
                                })),7)
                .collectMap(Map.Entry::getKey, Map.Entry::getValue)
                .map(HealthCompatibility::report)
                .cache(Duration.ofSeconds(1));
    }

    private record Pool(List<URI> instances, List<URI> writers) {}

    private static AtomicInteger gauge(MeterRegistry registry,String service,String state) {
        var count = new AtomicInteger(-1);
        registry.gauge("enjoy.instances",io.micrometer.core.instrument.Tags.of("service",service,"state",state),count);
        return count;
    }

    static boolean healthy(JsonNode data) {
        return data != null && "UP".equals(data.path("status").asString(""))
                && CHECKS.stream().allMatch(k -> "UP".equals(data.at("/components/"+k+"/status").asString("")));
    }

    static Report report(Map<String, JsonNode> replies) {
        var services = new TreeMap<String, Status>();
        var components = new TreeMap<String, Status>();
        for (var name : ServiceDirectory.NAMES) {
            if (name.equals("gateway") || name.equals("agent")) continue;
            var response = replies.get(name);
            boolean up = response != null && response.path("status").asString("").equals("UP");
            for (var key : CHECKS) {
                boolean ready = response != null &&
                        response.at("/components/" + key + "/status").asString("").equals("UP");
                up &= ready;
                if (!ready || !components.containsKey(key)) {
                    components.put(key, new Status(ready ? "UP" : "DOWN"));
                }
            }
            services.put(name, new Status(up ? "UP" : "DOWN"));
        }
        boolean ready = services.values().stream().allMatch(s -> s.status().equals("UP"));
        return new Report(ready ? "UP" : "DOWN", components, services);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain next) {
        var request = exchange.getRequest();
        if (!HttpMethod.GET.equals(request.getMethod())) return next.filter(exchange);
        return switch (request.getURI().getRawPath()) {
            case "/api/health" -> send(exchange, HttpStatus.OK, Map.of("status", "UP", "application", "enjoy-gateway"));
            case "/actuator/health/infra" -> infrastructure.flatMap(data -> send(exchange,
                    data.status().equals("UP") ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE, data));
            default -> next.filter(exchange);
        };
    }

    private Mono<Void> send(ServerWebExchange exchange, HttpStatus status, Object data) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().setCacheControl("no-store");
        return response.writeWith(Mono.just(response.bufferFactory().wrap(mapper.writeValueAsBytes(data))));
    }
}
