package com.enjoyrent.promotion.service;

import com.enjoyrent.common.business.AssistantReadGate;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Fixed origin, bounded payload including chunked responses. Never include a provider URI in exceptions. */
@Component
class TransitHttp {
    enum Operation {
        PLACE("place/text"), TRANSIT("direction/transit/integrated");
        final String path;
        Operation(String path){this.path=path;}
    }
    private final HttpClient client;
    private MeterRegistry metrics;
    @Autowired(required = false)
    void attachMetrics(MeterRegistry registry) {
        this.metrics = registry;
    }
    private final AssistantReadGate permits=new AssistantReadGate(2, 1200);
    // A concurrency cap alone still permits bursts when calls return quickly.
    // Reserve only a start instant, never provider data or query text.
    private final Pacer places = new Pacer(410);
    private final Pacer routes = new Pacer(400);
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(TransitHttp.class);
    enum Problem { CONFIG, LOCAL_BUSY, HTTP, TIMEOUT, RATE, QUOTA, PERMISSION, PROVIDER, IO, INTERRUPTED }

    static final class Pacer {
        private final long nanos;
        private long next;
        Pacer(int spacingMillis) { nanos=TimeUnit.MILLISECONDS.toNanos(spacingMillis); }
        synchronized long reserve(long now) {
            long wait=next==0?0:Math.max(0,next-now);
            next=now+wait+nanos;
            return wait;
        }
        // Pace each API independently. A waiting place lookup must not
        // hold one of the two network permits or block a ready transit call.
        private final ReentrantLock lane = new ReentrantLock(true);

        boolean enter(AssistantReadGate permits) throws InterruptedException {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3100);
            if (!lane.tryLock(3100, TimeUnit.MILLISECONDS)) return false;
            try {
                for (;;) {
                    long now = System.nanoTime();
                    long wait;
                    synchronized (this) {
                        wait = next == 0 ? 0 : Math.max(0, next - now);
                    }
                    if (until - now < wait) return false;
                    if (wait == 0) break;
                    TimeUnit.NANOSECONDS.sleep(wait);
                }
                if (!permits.enter()) return false;
                long now = System.nanoTime();
                synchronized (this) {
                    if (now > until || (next != 0 && next - now > 0)) {
                        permits.leave();
                        return false;
                    }
                    reserve(now);
                }
                return true;
            } finally {
                lane.unlock();
            }
        }

        synchronized void coolDown() {
            long now = System.nanoTime();
            long delay = TimeUnit.SECONDS.toNanos(1);
            if (next == 0 || next - now < delay) next = now + delay;
        }
    }

    static Problem classify(String code) {
        return switch(code) {
            case "10004","10014","10015","10019","10020","10021","10029" -> Problem.RATE;
            case "10003","10010" -> Problem.QUOTA;
            case "10001","10005","10007","10008","10009","10012","10013","10026" -> Problem.PERMISSION;
            default -> Problem.PROVIDER;
        };
    }

    private static Unavailable reject(Operation operation, Problem reason) {
        // Never log arbitrary error strings, response content, URIs, or exception causes.
        LOG.warn("transit operation={} failure={}",operation,reason);
        return new Unavailable(reason);
    }
    private final String key;
    private final ObjectMapper json;
    @Autowired
    TransitHttp(@Value("${app.location.amap-key:}") String key, ObjectMapper json) {
        this(key, json, HttpClient.newBuilder().connectTimeout(Duration.ofMillis(3300))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    TransitHttp(String key, ObjectMapper json, HttpClient client) {
        this.key = key;
        this.json = json;
        this.client = client;
    }
    private static String encode(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8);}

    /**
     * Only finite tags. The provider timer starts immediately before send.
     * Queue time includes pacing. Refused work is never a provider call.
     */
    private void observe(Operation operation, long start, long sent, Problem failure) {
        if (metrics == null) return;
        long now = System.nanoTime();
        String outcome = failure == null ? "OK" : failure.name();
        try {
            metrics.timer("enjoyrent.assistant.amap.queue", "operation", operation.name(),
                    "admission", sent == 0 ? "REJECTED" : "SENT")
                    .record((sent == 0 ? now : sent) - start, TimeUnit.NANOSECONDS);
            if (sent != 0) {
                metrics.timer("enjoyrent.assistant.amap.provider", "operation", operation.name(),
                        "outcome", outcome).record(now - sent, TimeUnit.NANOSECONDS);
            } else {
                metrics.counter("enjoyrent.assistant.amap.rejected", "operation", operation.name(),
                        "reason", outcome).increment();
            }
        } catch (RuntimeException ignored) {
            // Observability must not change availability or include request data in an exception.
        }
    }

    // A dormant process pays for the first TLS handshake. Give only the
    // first admitted PLACE request extra time. Later requests retain the
    // existing deadline. The queue and serialization consume this headroom.
    private final java.util.concurrent.atomic.AtomicBoolean cold = new java.util.concurrent.atomic.AtomicBoolean(true);

    static long requestMillis(boolean initial, long elapsedMillis) {
        long allowance = initial ? 3700 : 2300;
        return Math.max(0, Math.min(allowance, 5100 - Math.max(0, elapsedMillis)));
    }

    JsonNode read(Operation operation, Map<String, String> params) {
        long start = System.nanoTime();
        long sent = 0;
        boolean entered = false;
        Problem failure = null;
        try {
            if (key.isBlank()) throw new Unavailable(Problem.CONFIG);
            entered = (operation == Operation.PLACE ? places : routes).enter(permits);
            if (!entered) throw new Unavailable(Problem.LOCAL_BUSY);
            String query = params.entrySet().stream()
                    .map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                    .collect(Collectors.joining("&"));
            var uri = URI.create("https://restapi.amap.com/v5/" + operation.path + "?" + query + "&key=" + encode(key));
            boolean initial = operation == Operation.PLACE && cold.compareAndSet(true, false);
            long remaining = requestMillis(initial, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            if (remaining <= 0) throw new Unavailable(Problem.LOCAL_BUSY);
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(remaining)).GET().build();
            sent = System.nanoTime();
            var response = client.send(request, ignored -> new BoundedBody());
            if (response.statusCode() != 200)
                throw new Unavailable(response.statusCode() == 429 ? Problem.RATE : Problem.HTTP);
            var doc = json.readTree(response.body());
            if (!"1".equals(doc.path("status").asString("")) || !"10000".equals(doc.path("infocode").asString("")))
                throw new Unavailable(classify(doc.path("infocode").asString("")));
            return doc;
        } catch (Unavailable ex) {
            failure = ex.reason;
            if (failure == Problem.RATE) (operation == Operation.PLACE ? places : routes).coolDown();
            throw reject(operation, failure);
        } catch (HttpTimeoutException ex) {
            failure = Problem.TIMEOUT;
            throw reject(operation, failure);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            failure = Problem.INTERRUPTED;
            throw reject(operation, failure);
        } catch (Exception ex) {
            failure = Problem.IO;
            throw reject(operation, failure);
        } finally {
            if (entered) permits.leave();
            observe(operation, start, sent, failure);
        }
    }

    static final class Unavailable extends RuntimeException {
        final Problem reason;
        Unavailable() { this(Problem.IO); }
        Unavailable(Problem reason) {
            super("地图暂时无法核实", null, false, false);
            this.reason = reason;
        }
    }

    static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate=HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long size;
        public CompletionStage<byte[]> getBody(){return delegate.getBody();}
        public void onSubscribe(Flow.Subscription s){subscription=s;delegate.onSubscribe(s);}
        public void onError(Throwable t){delegate.onError(new Unavailable());}
        public void onComplete(){delegate.onComplete();}
        public void onNext(List<ByteBuffer> data) {
            for(var part:data) {
                size+=part.remaining();
                if(size>768*1024){
                    subscription.cancel();
                    delegate.onError(new Unavailable());
                    return;
                }
            }
            delegate.onNext(data);
        }
    }
}
