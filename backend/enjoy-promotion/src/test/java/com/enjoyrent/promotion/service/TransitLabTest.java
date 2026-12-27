package com.enjoyrent.promotion.service;

import com.enjoyrent.promotion.dto.CommuteContracts.*;
import com.enjoyrent.transport.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.*;

/**
 * Test classpath only. JSON lines over a private process pipe with isolated synthetic rentals.
 * There is no listening socket and no real account access. Never record provider replies.
 */
public final class TransitLabTest {
    private TransitLabTest(){}
    public static void main(String[] args) throws Exception {
        var json=new ObjectMapper();
        var rpc=mock(InternalClient.class);
        var names=List.of("钱江湾花园","江南豪园","白金海岸","温馨人家","中兴花园","倾城之恋");
        var homes=new ArrayList<Inventory.Listing>();
        for(int i=0;i<names.size();i++)homes.add(CommuteServiceTest.home(i+11L,names.get(i),false));
        when(rpc.call("user","/internal/users/owner",1L,PublicIdentity.Owner.class))
                .thenReturn(new PublicIdentity.Owner(1L,null));
        when(rpc.call(eq("property"),eq("/internal/inventory/units"),any(Display.Keys.class),eq(Inventory.Listing[].class)))
                .thenReturn(homes.toArray(Inventory.Listing[]::new));
        var pipe=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        var transport = new TransitHttp(Objects.requireNonNull(pipe.readLine()),json);
        var metrics = new SimpleMeterRegistry();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            transport.attachMetrics(metrics);
            var planner = new CommuteService(rpc, json, transport);
            planner.attachMetrics(metrics);
            var slots = new Semaphore(12, true);
            System.out.println("LAB_READY");
            String line;
            while ((line = pipe.readLine()) != null) {
                JsonNode body;
                try {
                    body = json.readTree(line);
                } catch (RuntimeException ex) {
                    System.out.println("LAB_JSON null");
                    continue;
                }
                // Old synchronous callers have no sequence number. Concurrent tests share
                // the very same admission controls and provider pacer as the deployed code.
                String seq = body.path("seq").asString("");
                if (seq.matches("[0-9]{1,9}")) {
                    slots.acquire();
                    threads.submit(() -> {
                        try {
                            respond(json, body, planner, metrics, "LAB_REPLY " + seq + " ");
                        } finally {
                            slots.release();
                        }
                    });
                } else {
                    respond(json, body, planner, metrics, "LAB_JSON ");
                }
            }
        } finally {
            metrics.close();
        }
    }

    private static void respond(ObjectMapper json, JsonNode body, CommuteService planner,
                                SimpleMeterRegistry metrics, String prefix) {
        try {
            if ("metrics".equals(body.path("op").asString(""))) {
                System.out.println(prefix + json.writeValueAsString(snapshot(metrics)));
                return;
            }
            var q = body.path("body");
            var destination = q.has("destination") ? q.path("destination") : q;
            if (!Set.of("杭州东站","武林广场","杭州站","西湖文化广场","火车东站").contains(destination.path("name").asString("")))
                throw new IllegalArgumentException();
            Object reply = switch (body.path("op").asString("")) {
                case "resolve" -> planner.resolve(json.treeToValue(q, Query.class));
                case "estimate" -> planner.estimate(json.treeToValue(q, Request.class),1L);
                default -> throw new IllegalArgumentException();
            };
            System.out.println(prefix + json.writeValueAsString(reply));
        } catch (Exception ignored) {
            System.out.println(prefix + "null");
        } finally {
            System.out.flush();
        }
    }

    private static List<Map<String,Object>> snapshot(SimpleMeterRegistry metrics) {
        List<Map<String,Object>> rows = new ArrayList<>();
        for (var meter : metrics.getMeters()) {
            var id = meter.getId();
            var row = new LinkedHashMap<String,Object>();
            row.put("metric", id.getName().substring(id.getName().lastIndexOf('.') + 1));
            for (var tag : id.getTags()) row.put(tag.getKey(),tag.getValue());
            if (meter instanceof io.micrometer.core.instrument.Timer timer) {
                row.put("count",timer.count());
                row.put("elapsedMs",Math.round(timer.totalTime(TimeUnit.MILLISECONDS)));
            } else if (meter instanceof io.micrometer.core.instrument.Counter counter) {
                row.put("count",Math.round(counter.count()));
            }
            rows.add(row);
        }
        return rows;
    }
}
