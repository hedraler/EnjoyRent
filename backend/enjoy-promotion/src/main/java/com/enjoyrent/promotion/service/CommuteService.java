package com.enjoyrent.promotion.service;

import com.enjoyrent.common.business.AssistantReadGate;

import com.enjoyrent.common.business.PublicRental;
import com.enjoyrent.promotion.dto.CommuteContracts.*;
import com.enjoyrent.transport.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;

import static com.enjoyrent.common.business.BusinessRules.bad;

/** Read-only map capability. Resolve a public POI again on each estimate, including follow-ups. */
@Service
public class CommuteService {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private final InternalClient rpc;
    private final ObjectMapper json;
    private final TransitPlanner planner;
    private final AssistantReadGate batches=new AssistantReadGate(8, 150);

    // Authorize each caller before joining. Only the provider phase of an
    // identical, unfinished request from the same subject may be shared.
    private final AssistantReadGate admissions = new AssistantReadGate(10, 150);
    private final ConcurrentHashMap<Flight, CompletableFuture<Estimates>> active = new ConcurrentHashMap<>();
    private record Flight(long subject, Request request, Map<Long, Query> approved) {
        @Override public String toString() { return "[active transit read]"; }
    }
    private enum Admission { OVERLOAD, BUSY, START, JOIN, TIMEOUT, INTERRUPTED, FAILED, STALE, LOCATION_JOIN, DEFERRED }
    private MeterRegistry metrics;
    @Autowired(required = false)
    void attachMetrics(MeterRegistry registry) { this.metrics = registry; }

    private void count(Admission event) {
        if (metrics == null) return;
        try {
            metrics.counter("enjoyrent.assistant.amap.batches", "event", event.name()).increment();
        } catch (RuntimeException ignored) {
            // Operational telemetry is never required for authorization or a response.
        }
    }

    public CommuteService(InternalClient rpc, ObjectMapper json, TransitHttp http){
        this.rpc=rpc;
        this.json=json;
        this.planner=new TransitPlanner(http);
    }

    private final ConcurrentHashMap<Query,CompletableFuture<Places>> resolving=new ConcurrentHashMap<>();
    private final AssistantReadGate names=new AssistantReadGate(12, 120);
    private static final Places UNAVAILABLE=new Places("UNAVAILABLE",List.of());

    // Only concurrent, identical validations of a public name can join an
    // unfinished read. No coordinates, itineraries, actors or historical result.
    // Each estimate still validates its own tenant, properties and destination.
    public Places resolve(Query query){
        if(!names.enter())return UNAVAILABLE;
        try {
            var mine=new CompletableFuture<Places>();
            var running=resolving.putIfAbsent(query,mine);
            if(running!=null){
                try { return running.get(3600, TimeUnit.MILLISECONDS); }
                catch(InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return UNAVAILABLE;
                } catch(ExecutionException | TimeoutException ex){ return UNAVAILABLE; }
            }
            Places result=UNAVAILABLE;
            try {
                result=resolveOnce(query);
                return result;
            } finally {
                resolving.remove(query,mine);
                mine.complete(result);
            }
        } finally {
            names.leave();
        }
    }

    private Places resolveOnce(Query query){
        try {
            var hits=planner.lookup(query,false);
            var choices=hits.stream().map(TransitPlanner.Spot::choice).limit(6).toList();
            if(hits.isEmpty() || hits.size()==1 && hits.getFirst().point()==null)return new Places("UNKNOWN",List.of());
            return new Places(hits.size()==1?"UNIQUE":"AMBIGUOUS",choices);
        } catch(TransitHttp.Unavailable ex){
            return new Places("UNAVAILABLE",List.of());
        }
    }

    private static boolean outside(Integer n, int max) {
        return n != null && (n < 0 || n > max);
    }

    public Estimates estimate(Request request,long actor) {
        var ids=request.origins().stream().map(Origin::unitId).toList();
        var now=LocalDateTime.now(ZONE);
        var departure=LocalDateTime.of(request.day(),LocalTime.parse(request.departure()));
        if(ids.isEmpty() || ids.size()>3 || new HashSet<>(ids).size()!=ids.size()
                || request.checkAll() && ids.size()>2
                || outside(request.maxTransfers(), 10) || outside(request.maxWalkMeters(), 20000)
                || outside(request.maxWalkSeconds(), 7200)
                || request.metroLine() != null && (!request.metro() || request.metroLine() < 1 || request.metroLine() > 99)
                || request.limitSeconds() != null && (request.limitSeconds()<1 || request.limitSeconds()>30000)
                || departure.isBefore(now.minusMinutes(1)) || departure.isAfter(now.plusDays(15)))
            throw bad("请核对房源、日期和出发时间");
        if (!admissions.enter()) {
            count(Admission.OVERLOAD);
            return unknown(request, "BUSY");
        }
        try {
            var owner=rpc.call("user","/internal/users/owner",actor,PublicIdentity.Owner.class);
            if(owner.userId()!=actor)throw new IllegalStateException("身份不符");
            var homes=rpc.call("property","/internal/inventory/units",new Display.Keys(ids),Inventory.Listing[].class);
            var approved = Map.copyOf(approvedOrigins(request, homes, owner));
            if (approved.isEmpty()) {
                count(Admission.STALE);
                return unknown(request, "STALE");
            }
            Request frozen = new Request(request.destination(), request.selected(), request.day(),
                    request.departure(), request.strategy(), request.metro(), List.copyOf(request.origins()), request.limitSeconds(), request.checkAll(),
                    request.maxTransfers(), request.maxWalkMeters(), request.maxWalkSeconds(), request.metroLine());
            return share(new Flight(actor, frozen, approved));
        } finally {
            admissions.leave();
        }
    }

    private Estimates share(Flight key) {
        var mine = new CompletableFuture<Estimates>();
        var existing = active.putIfAbsent(key, mine);
        if (existing != null) {
            count(Admission.JOIN);
            try {
                // Leave room for the original callback's six-second transport deadline.
                return existing.get(5100, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ex) {
                count(Admission.TIMEOUT);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                count(Admission.INTERRUPTED);
            } catch (ExecutionException ex) {
                count(Admission.FAILED);
            }
            return unknown(key.request(), "UNAVAILABLE");
        }
        Estimates answer = null;
        try {
            answer = estimateOnce(key);
            return answer;
        } finally {
            // The map never contains a completed result, including on failure.
            // A cancelled follower cannot interrupt or evict the leader.
            active.remove(key, mine);
            if (answer != null) mine.complete(answer);
            else mine.completeExceptionally(new IllegalStateException("未取得路线"));
        }
    }

    private record Location(long subject, Query query, boolean residence) {
        @Override public String toString() { return "[pending public location]"; }
    }

    private final ConcurrentHashMap<Location, CompletableFuture<List<TransitPlanner.Spot>>> locations =
            new ConcurrentHashMap<>();

    // Never use resolve() results or completed lookups here: every estimate
    // revalidates the selected public place. The key is not a provider coordinate.
    private List<TransitPlanner.Spot> lookup(long subject, Query query, boolean residence) {
        Location key = new Location(subject,query,residence);
        var mine = new CompletableFuture<List<TransitPlanner.Spot>>();
        var running = locations.putIfAbsent(key, mine);
        if (running != null) {
            count(Admission.LOCATION_JOIN);
            try {
                return running.get(3600, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new TransitHttp.Unavailable(TransitHttp.Problem.INTERRUPTED);
            } catch (TimeoutException ex) {
                throw new TransitHttp.Unavailable(TransitHttp.Problem.LOCAL_BUSY);
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof TransitHttp.Unavailable problem) throw problem;
                throw new TransitHttp.Unavailable();
            }
        }
        List<TransitPlanner.Spot> result = null;
        TransitHttp.Unavailable failed = null;
        try {
            result = planner.lookup(query, residence);
            return result;
        } catch (TransitHttp.Unavailable ex) {
            failed = ex;
            throw ex;
        } finally {
            locations.remove(key, mine);
            if (result != null) mine.complete(result);
            else mine.completeExceptionally(failed == null ? new TransitHttp.Unavailable() : failed);
        }
    }

    private Estimates estimateOnce(Flight key) {
        Request request = key.request();
        var approved = key.approved();
        if (!batches.enter()) {
            count(Admission.BUSY);
            return unknown(request, "BUSY");
        }
        count(Admission.START);
        // One deadline for resolving the destination and all origins, not
        // another full timeout for each future. The callback itself allows 6 s.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(4900);
        try {
            var hits = lookup(key.subject(),request.destination(),false);
            if (hits.size()!=1 || !hits.getFirst().choice().id().equals(request.selected())
                    || hits.getFirst().point()==null) return unknown(request,"DESTINATION_CHANGED");
            String end = hits.getFirst().point();
            // Always retain the customer's checked order, including a price sort.
            // At high fan-in, give each distinct search a first attempt before
            // scheduling additional origins. The physical HTTP cap stays at two.
            int width = active.size() > 2 ? 1 : 2;
            var answered = new java.util.concurrent.atomic.AtomicBoolean();
            Map<Query,Future<Outcome>> futures = new LinkedHashMap<>();
            try (var workers = Executors.newFixedThreadPool(width, Thread.ofVirtual().factory())) {
                for (Origin o : request.origins()) {
                    Query q = approved.get(o.unitId());
                    if (q == null || futures.containsKey(q)) continue;
                    boolean first = futures.isEmpty();
                    futures.put(q, workers.submit(() -> {
                        if (!first && !request.checkAll() && !roomForExtra(
                                TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime()), active.size(),
                                answered.get(), request.limitSeconds())) {
                            count(Admission.DEFERRED);
                            return new Outcome("DEFERRED",null);
                        }
                        Outcome result = plan(key.subject(), q, end, request);
                        if (satisfies(result.route(),request)) answered.set(true);
                        return result;
                    }));
                }
                List<Estimate> items = new ArrayList<>();
                try {
                    for (Origin o : request.origins()) {
                        var job = futures.get(approved.get(o.unitId()));
                        Outcome result = new Outcome("STALE",null);
                        if (job != null) try {
                            result = job.get(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
                        } catch (TimeoutException ex) {
                            count(Admission.TIMEOUT);
                            result = new Outcome("BUSY",null);
                        } catch (ExecutionException ex) {
                            result = new Outcome("UNAVAILABLE",null);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            return unknown(request,"UNAVAILABLE");
                        }
                        items.add(new Estimate(o.unitId(),o.revision(),result.status(),result.route()));
                    }
                    return new Estimates(Instant.now().toString(),List.copyOf(items));
                } finally {
                    futures.values().forEach(f -> f.cancel(true));
                }
            }
        } catch (TransitHttp.Unavailable ex) {
            return unknown(request, problemStatus(ex));
        } finally {
            batches.leave();
        }
    }

    static boolean roomForExtra(long leftMillis, int concurrent, boolean answered, Integer limitSeconds) {
        int waiting = Math.max(0, concurrent-1);
        if (limitSeconds != null && concurrent > 2) {
            // A validated first match frees both paced lanes for someone with
            // no result. A miss gets priority for the next origin in this batch.
            return !answered && leftMillis > 850L + 140L * waiting;
        }
        return leftMillis > 850L + 410L * waiting;
    }

    static boolean satisfies(Route route, Request request) {
        return route != null && request.limitSeconds() != null
                && route.seconds() <= request.limitSeconds()
                && TransitPlanner.fitsLegs(route, request);
    }

    private static String problemStatus(TransitHttp.Unavailable problem) {
        return problem.reason == TransitHttp.Problem.LOCAL_BUSY ? "BUSY" : "UNAVAILABLE";
    }

    private Map<Long,Query> approvedOrigins(Request request, Inventory.Listing[] homes, PublicIdentity.Owner owner){
        Map<Long,Query> result=new LinkedHashMap<>();
        var ids=request.origins().stream().map(Origin::unitId).toList();
        for(var home:homes){
            if(!home.visible() || home.owner()==owner.userId()
                    || owner.verifiedId()!=null && Objects.equals(owner.verifiedId(),home.ownerRef()))continue;
            var ref=json.readTree(home.snapshot()).path("input").path("publicPlaceId").asString("");
            if(!("hz-"+home.id()+"-v"+home.version()).equals(ref))continue;
            var available=PublicRental.available(json,home,ids);
            for(var o:request.origins()){
                var unit=available.get(o.unitId());
                if(unit==null || !home.units().contains(o.unitId()) || unit.revision()!=o.revision()
                        || !ref.equals(o.publicPlaceId()) || !unit.city().matches("杭州市?")
                        || !unit.district().matches("[\\p{IsHan}]{1,6}区"))continue;
                if(result.put(o.unitId(),new Query(unit.community(),unit.district()))!=null)
                    throw bad("房源引用重复");
            }
        }
        return result;
    }

    record Outcome(String status, Route route) {}
    private Outcome plan(long subject, Query origin,String end,Request request){
        try {
            var hits=lookup(subject,origin,true);
            if(hits.size()!=1 || hits.getFirst().point()==null)return new Outcome("NO_ENTRANCE",null);
            var route=planner.transit(hits.getFirst().point(),end,request);
            return route==null?new Outcome("NO_VERIFIED_ROUTE",null):new Outcome("OK",route);
        } catch(TransitHttp.Unavailable ex) {
            return new Outcome(problemStatus(ex),null);
        }
    }
    private Estimates unknown(Request request,String status){
        return new Estimates(Instant.now().toString(),request.origins().stream()
                .map(o -> new Estimate(o.unitId(),o.revision(),status,null)).toList());
    }
}
