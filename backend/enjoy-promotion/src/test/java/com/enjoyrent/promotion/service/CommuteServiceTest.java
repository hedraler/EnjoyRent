package com.enjoyrent.promotion.service;

import com.enjoyrent.promotion.dto.CommuteContracts.*;
import com.enjoyrent.transport.*;
import java.nio.ByteBuffer;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.enjoyrent.promotion.service.TransitHttp.Operation.*;

class CommuteServiceTest {
    private final ObjectMapper json=new ObjectMapper();
    private final InternalClient rpc=mock(InternalClient.class);
    private final TransitHttp http=mock(TransitHttp.class);
    private final CommuteService service=new CommuteService(rpc,json,http);
    private static final Query END=new Query("示例车站","");
    private static final String POI="""
            {"id":"TEST1","name":"示例车站","cityname":"杭州市","adname":"上城区",
             "typecode":"150200","location":"120.000001,30.000001"}
            """;
    private static final String GATE="""
            {"id":"TEST2","name":"示例花园","cityname":"杭州市","adname":"滨江区","typecode":"120302",
             "location":"120.000002,30.000002","navi":{"entr_location":"120.000003,30.000003"}}
            """;
    private static final String TRIP="""
            {"cost":{"duration":"1800"},"walking_distance":200,"segments":[
             {"walking":{"cost":{"duration":"170"},"distance":"200"},"bus":{"buslines":[
               {"name":"示例一号线(北--南)","type":"地铁线路","via_num":"3","cost":{"duration":"900"},
                "departure_stop":{"name":"甲站"},"arrival_stop":{"name":"乙站"}}]}},
             {"bus":{"buslines":[{"name":"示例公交","type":"公交线路","via_num":"1","cost":{"duration":"580"},
                "departure_stop":{"name":"乙站"},"arrival_stop":{"name":"丙站"}}]}}]}
            """;
    private static Request query(){
        return new Request(END,"TEST1",LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1),"08:00","subway",
                true,List.of(new Origin(11,3,"hz-11-v3")));
    }

    static Inventory.Listing home(long id,String community,boolean rented){
        String doc="""
                {"input":{"city":"杭州市","district":"滨江区","community":"%s","publicPlaceId":"hz-%d-v3","title":"合成房源"},
                 "units":[{"id":%d,"name":"演示整租","area":40,"monthlyRentFen":300000,"details":{}}]}
                """.formatted(community,id,id);
        return new Inventory.Listing(id,2,3L,3,1,true,"WHOLE",doc,List.of(id),rented?List.of(id):List.of(),Instant.EPOCH);
    }
    @BeforeEach void arrange(){
        when(rpc.call("user","/internal/users/owner",1L,PublicIdentity.Owner.class))
                .thenReturn(new PublicIdentity.Owner(1L,null));
        inventory(home(11,"示例花园",false));
    }
    private void inventory(Inventory.Listing home){
        when(rpc.call(eq("property"),eq("/internal/inventory/units"),any(Display.Keys.class),eq(Inventory.Listing[].class)))
                .thenReturn(new Inventory.Listing[]{home});
    }
    private void maps(String end,String gate,String route){
        when(http.read(eq(PLACE),anyMap())).thenReturn(json.readTree("{\"pois\":["+end+"]}"),json.readTree("{\"pois\":["+gate+"]}"));
        when(http.read(eq(TRANSIT),anyMap())).thenReturn(json.readTree("{\"route\":{\"transits\":["+route+"]}}"));
    }


    @Test void invalidDistrictIsRejectedBeforeAnyInternalMapCall() {
        for (String invalid: Arrays.asList(null, "无效", "123", "带空白 区")) {
            assertEquals("UNKNOWN",service.resolve(new Query("示例车站",invalid)).status());
        }
        verifyNoInteractions(http);
    }

    @Test void exactPublicEntranceAndOneItinerary(){
        maps(POI,GATE,TRIP);
        var result=service.estimate(query(),1L).items().getFirst();
        assertEquals("OK",result.status());
        assertEquals(1800,result.route().seconds());
        assertEquals(1,result.route().transfers());
        assertEquals(3,result.route().legs().size());
        assertEquals(4,result.route().legs().get(1).stops());
        assertEquals("南",result.route().legs().get(1).direction());
        assertNull(result.route().legs().get(2).direction());
        assertFalse(json.writeValueAsString(result).contains("120.00"));
        verify(http).read(eq(TRANSIT),argThat(m -> "120.000003,30.000003".equals(m.get("origin"))
                && "08-00".equals(m.get("time")) && "7".equals(m.get("strategy"))));
    }

    @Test void noFallbackFromGateToResidentialCentroid(){
        maps(POI,GATE.replace("entr_location","ignored"),TRIP);
        assertEquals("NO_ENTRANCE",service.estimate(query(),1L).items().getFirst().status());
        verify(http,never()).read(eq(TRANSIT),anyMap());
    }
    @Test void tenantCannotUseWithdrawnOccupiedOrUnrelatedVersion(){
        inventory(home(11,"示例花园",true));
        assertEquals("STALE",service.estimate(query(),1L).items().getFirst().status());
        inventory(home(12,"示例花园",false));
        assertEquals("STALE",service.estimate(query(),1L).items().getFirst().status());
        verifyNoInteractions(http);
    }
    @Test void disabledUnavailableAndAmbiguousNeverGuess(){
        assertEquals("UNKNOWN",service.resolve(new Query("示例路19号","")).status());
        verifyNoInteractions(http);
        maps(POI+","+POI.replace("TEST1","TEST3"),GATE,TRIP);
        assertEquals("AMBIGUOUS",service.resolve(END).status());
        when(http.read(eq(PLACE),anyMap())).thenThrow(new TransitHttp.Unavailable());
        assertEquals("UNAVAILABLE",service.resolve(END).status());
    }
    @Test void cannotRebindAChangedDestinationOrCallTransit(){
        maps(POI.replace("TEST1","TEST4"),GATE,TRIP);
        assertEquals("DESTINATION_CHANGED",service.estimate(query(),1L).items().getFirst().status());
        verify(http,never()).read(eq(TRANSIT),anyMap());
    }
    @Test void busOnlyCannotProveStrictMetro(){
        maps(POI,GATE,TRIP.replace("地铁线路","公交"));
        assertEquals("NO_VERIFIED_ROUTE",service.estimate(query(),1L).items().getFirst().status());
    }
    @Test void missingTimeOrAmbiguousStationIsUnknown(){
        assertNull(TransitPlanner.parse(json.readTree(TRIP.replace("1800","unknown"))));
        assertNull(TransitPlanner.parse(json.readTree(TRIP.replace("丙站",""))));
    }
    @Test void onlyOverlappingNameChecksShareAReadAndNoCompletedResultSurvives() throws Exception {
        var started=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var reads=new java.util.concurrent.atomic.AtomicInteger();
        when(http.read(eq(PLACE),anyMap())).thenAnswer(i -> {
            reads.incrementAndGet();
            started.countDown();
            if(!release.await(3,TimeUnit.SECONDS))throw new AssertionError("follower did not start");
            return json.readTree("{\"pois\":["+POI+"]}");
        });
        var original=new FutureTask<>(()->service.resolve(END));
        var overlapping=new FutureTask<>(()->service.resolve(END));
        Thread.startVirtualThread(original);
        assertTrue(started.await(3,TimeUnit.SECONDS));
        var second=Thread.startVirtualThread(overlapping);
        try {
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
            while(second.getState()!=Thread.State.TIMED_WAITING && System.nanoTime()<until)
                Thread.sleep(2);
            assertEquals(Thread.State.TIMED_WAITING,second.getState());
        } finally { release.countDown(); }
        assertEquals("UNIQUE",original.get(2,TimeUnit.SECONDS).status());
        assertEquals(original.get(),overlapping.get(2,TimeUnit.SECONDS));
        assertEquals(1,reads.get());
        assertEquals("UNIQUE",service.resolve(END).status());
        assertEquals(2,reads.get());
        // A failed read leaves no cached decision either.
        doThrow(new TransitHttp.Unavailable()).when(http).read(eq(PLACE),anyMap());
        assertEquals("UNAVAILABLE",service.resolve(END).status());
        doReturn(json.readTree("{\"pois\":[]}")).when(http).read(eq(PLACE),anyMap());
        assertEquals("UNKNOWN",service.resolve(END).status());
    }


    private void holdTrip(CountDownLatch start, CountDownLatch release) {
        when(http.read(eq(PLACE),anyMap())).thenAnswer(i -> {
            Map<String, String> p = i.getArgument(1);
            String poi = END.name().equals(p.get("keywords")) ? POI : GATE;
            return json.readTree("{\"pois\":[" + poi + "]}");
        });
        when(http.read(eq(TRANSIT),anyMap())).thenAnswer(i -> {
            start.countDown();
            if (!release.await(4,TimeUnit.SECONDS)) throw new AssertionError("timeout in test");
            return json.readTree("{\"route\":{\"transits\":[" + TRIP + "]}}");
        });
    }

    private void awaitJoin(io.micrometer.core.instrument.MeterRegistry meters, int n) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        var meter = meters.counter("enjoyrent.assistant.amap.batches", "event", "JOIN");
        while (meter.count() < n && System.nanoTime() < deadline) Thread.sleep(2);
        assertEquals(n, (int)meter.count());
    }

    @Test void eightOverlappingIdenticalReadsCheckEachOwnerButUseOneProviderBatch() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        holdTrip(started, release);
        var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        service.attachMetrics(registry);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = new ArrayList<Future<Estimates>>();
            requests.add(pool.submit(() -> service.estimate(query(), 1)));
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                for (int n=1; n<8; n++) requests.add(pool.submit(() -> service.estimate(query(), 1)));
                awaitJoin(registry, 7);
                verify(rpc, times(8)).call("user","/internal/users/owner",1L,PublicIdentity.Owner.class);
                verify(rpc, times(8)).call(eq("property"),eq("/internal/inventory/units"),
                        any(Display.Keys.class),eq(Inventory.Listing[].class));
            } finally { release.countDown(); }
            for (var r : requests) {
                var answer = r.get(3, TimeUnit.SECONDS);
                assertEquals("OK", answer.items().getFirst().status());
                assertThrows(UnsupportedOperationException.class, () -> answer.items().clear());
            }
            verify(http, times(1)).read(eq(TRANSIT),anyMap());
            // An identical follow-up must resolve both the origin and the destination again.
            assertEquals("OK", service.estimate(query(),1L).items().getFirst().status());
            verify(http, times(2)).read(eq(TRANSIT),anyMap());
            verify(http, times(4)).read(eq(PLACE),anyMap());
        } finally { registry.close(); }
    }

    @Test void sameInputsCannotJoinAnotherTenantOrAStaleOrigin() throws Exception {
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        holdTrip(started, release);
        doReturn(new PublicIdentity.Owner(4L,null)).when(rpc).call("user","/internal/users/owner",4L,PublicIdentity.Owner.class);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> service.estimate(query(),1));
            var b = pool.submit(() -> service.estimate(query(),4));
            try {
                assertTrue(started.await(3,TimeUnit.SECONDS));
                inventory(home(11,"示例花园",true));
                assertEquals("STALE", service.estimate(query(),1).items().getFirst().status());
                verify(http, times(2)).read(eq(TRANSIT),anyMap());
            } finally { release.countDown(); }
            assertEquals("OK",a.get(2,TimeUnit.SECONDS).items().getFirst().status());
            assertEquals("OK",b.get(2,TimeUnit.SECONDS).items().getFirst().status());
        }
    }

    @Test void strategyOrTimeChangeIsANewBatch() throws Exception {
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        holdTrip(started, release);
        Request q = query();
        Request other = new Request(q.destination(), q.selected(), q.day(), "08:20", "walk", q.metro(), q.origins());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> service.estimate(q,1));
            var b = pool.submit(() -> service.estimate(other,1));
            try { assertTrue(started.await(3,TimeUnit.SECONDS)); }
            finally { release.countDown(); }
            assertEquals("OK",a.get(2,TimeUnit.SECONDS).items().getFirst().status());
            assertEquals("OK",b.get(2,TimeUnit.SECONDS).items().getFirst().status());
            verify(http).read(eq(TRANSIT),argThat(m -> "08-20".equals(m.get("time")) && "3".equals(m.get("strategy"))));
        }
    }

    @Test void followerInterruptionDoesNotCancelOrEvictAnotherRead() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        holdTrip(started, release);
        var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        service.attachMetrics(registry);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> service.estimate(query(),1));
            Future<Estimates> c;
            try {
                assertTrue(started.await(3,TimeUnit.SECONDS));
                var waiting = new FutureTask<>(() -> service.estimate(query(),1));
                var t = Thread.startVirtualThread(waiting);
                awaitJoin(registry, 1);
                t.interrupt();
                assertEquals("UNAVAILABLE",waiting.get(2,TimeUnit.SECONDS).items().getFirst().status());
                c = pool.submit(() -> service.estimate(query(),1));
                awaitJoin(registry, 2);
            } finally { release.countDown(); }
            assertEquals("OK",a.get(2,TimeUnit.SECONDS).items().getFirst().status());
            assertEquals("OK",c.get(2,TimeUnit.SECONDS).items().getFirst().status());
            verify(http,times(1)).read(eq(TRANSIT),anyMap());
        } finally { registry.close(); }
    }

    @Test void variedTimesCanJoinOnlyTheOutstandingLookupNotTheItinerary() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        service.attachMetrics(registry);
        when(http.read(eq(PLACE),anyMap())).thenAnswer(i -> {
            Map<String, String> p = i.getArgument(1);
            boolean dest = END.name().equals(p.get("keywords"));
            if (dest) {
                started.countDown();
                if (!release.await(4,TimeUnit.SECONDS)) throw new AssertionError("lookup timed out");
            }
            return json.readTree("{\"pois\":[" + (dest ? POI : GATE) + "]}");
        });
        when(http.read(eq(TRANSIT),anyMap())).thenAnswer(i -> {
            Map<String, String> p = i.getArgument(1);
            int minute = Integer.parseInt(p.get("time").substring(3));
            String trip = TRIP.replace("1800", Integer.toString(1800 + minute));
            return json.readTree("{\"route\":{\"transits\":[" + trip + "]}}");
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new ArrayList<Future<Estimates>>();
            try {
                var q = query();
                for (int i=0; i<8; i++) {
                    var r = new Request(q.destination(), q.selected(), q.day(), "08:0"+i, q.strategy(), q.metro(), q.origins());
                    jobs.add(pool.submit(() -> service.estimate(r,1)));
                }
                assertTrue(started.await(3,TimeUnit.SECONDS));
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                var waiting = registry.counter("enjoyrent.assistant.amap.batches", "event", "LOCATION_JOIN");
                while (waiting.count()<7 && System.nanoTime()<until) Thread.sleep(2);
                assertEquals(7, waiting.count());
            } finally { release.countDown(); }
            for (int i=0; i<8; i++) {
                var row = jobs.get(i).get(3,TimeUnit.SECONDS).items().getFirst();
                assertEquals("OK",row.status());
                assertEquals(1800+i,row.route().seconds());
            }
            verify(http,times(8)).read(eq(TRANSIT), anyMap());
            verify(http,times(1)).read(eq(PLACE), argThat(m -> END.name().equals(m.get("keywords"))));
            assertEquals("OK",service.estimate(query(),1).items().getFirst().status());
            verify(http,times(2)).read(eq(PLACE), argThat(m -> END.name().equals(m.get("keywords"))));
        } finally { registry.close(); }
    }

    @Test void aPacedQueueCannotOccupyAnotherApisNetworkSlot() throws Exception {
        var places = new TransitHttp.Pacer(200);
        var routes = new TransitHttp.Pacer(200);
        var slots = new com.enjoyrent.common.business.AssistantReadGate(1,50);
        places.coolDown();
        var waiting = new FutureTask<>(() -> {
            try {
                if (places.enter(slots)) slots.leave();
                return false;
            } catch (InterruptedException ex) { return true; }
        });
        var t = Thread.startVirtualThread(waiting);
        long until = System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(500);
        while (t.getState()!=Thread.State.TIMED_WAITING && System.nanoTime()<until) Thread.sleep(2);
        try {
            assertEquals(Thread.State.TIMED_WAITING,t.getState());
            assertTrue(routes.enter(slots));
            slots.leave();
        } finally { t.interrupt(); }
        assertTrue(waiting.get(1, TimeUnit.SECONDS));
        assertTrue(slots.enter());
        assertFalse(slots.enter());
        slots.leave();
    }

    @Test void prioritizeSearchesWithoutAnEligibleRouteUnderPressure() {
        assertFalse(CommuteService.roomForExtra(3500,7,true,1800));
        assertTrue(CommuteService.roomForExtra(3500,7,false,1800));
        assertFalse(CommuteService.roomForExtra(400,7,false,1800));
        assertTrue(CommuteService.roomForExtra(3500,1,true,1800));
        assertTrue(CommuteService.roomForExtra(3500,3,true,null));
        Request q = query();
        var route = TransitPlanner.parse(json.readTree(TRIP));
        Request ask = new Request(q.destination(),q.selected(),q.day(),q.departure(),q.strategy(),true,q.origins(),1800);
        assertTrue(CommuteService.satisfies(route,ask));
        assertFalse(CommuteService.satisfies(null,ask));
        assertFalse(CommuteService.satisfies(TransitPlanner.parse(json.readTree(
                TRIP.replace("1800","1801"))),ask));
        assertFalse(CommuteService.satisfies(TransitPlanner.parse(json.readTree(
                TRIP.replace("地铁线路","公交"))),ask));
        assertFalse(CommuteService.satisfies(route,q));
    }
    @Test void oldRequestStillDecodesWithoutAThresholdAndInvalidHintsAreRejected() {
        Request q = query();
        var doc=json.readTree(json.writeValueAsString(q));
        ((tools.jackson.databind.node.ObjectNode)doc).remove("limitSeconds");
        ((tools.jackson.databind.node.ObjectNode)doc).remove("checkAll");
        var legacy = json.treeToValue(doc, Request.class);
        assertNull(legacy.limitSeconds());
        assertFalse(legacy.checkAll());
        ((tools.jackson.databind.node.ObjectNode)doc).put("limitSeconds",1800);
        Request lookup = json.treeToValue(doc,Request.class);
        assertEquals(1800,lookup.limitSeconds());
        assertFalse(lookup.checkAll());
        verifyNoInteractions(http);
        assertThrows(RuntimeException.class,()->service.estimate(
                new Request(q.destination(),q.selected(),q.day(),q.departure(),q.strategy(),true,q.origins(),0),1L));
        verifyNoInteractions(http);
    }

    @Test void aWalkingPreferenceCannotHideACompliantAlternative() {
        String tooSlow = TRIP.replace("1800","1801").replace("\"walking_distance\":200","\"walking_distance\":20");
        String within = TRIP.replace("\"walking_distance\":200","\"walking_distance\":350");
        String faster = TRIP.replace("1800","1700").replace("\"walking_distance\":200","\"walking_distance\":650");
        String busOnly = TRIP.replace("地铁线路","公交").replace("\"walking_distance\":200","\"walking_distance\":10");
        String choices = String.join(",",tooSlow,within,faster,busOnly);
        Request q = query();
        for (boolean all : new boolean[]{true,false}) {
            maps(POI,GATE,choices);
            Request ask = new Request(q.destination(),q.selected(),q.day(),q.departure(),"walk",true,q.origins(),1800,all);
            var result = service.estimate(ask,1L).items().getFirst();
            assertEquals(1800,result.route().seconds());
            assertEquals(350,result.route().meters());
            assertEquals("metro",result.route().legs().get(1).mode());
        }
        // The server must not rewrite a real 1801 into an 1800 when every alternative misses.
        maps(POI,GATE,tooSlow);
        var row = service.estimate(new Request(q.destination(),q.selected(),q.day(),q.departure(),"walk",true,
                q.origins(),1800,true),1L).items().getFirst();
        assertEquals(1801,row.route().seconds());
        assertEquals(20,row.route().meters());
    }

    @Test void preferFewerTransfersOnlyWithinTheTimeCap() {
        var direct = json.readTree(TRIP.replace("1800","1801"));
        ((tools.jackson.databind.node.ArrayNode)direct.path("segments")).remove(1);
        Request q = query();
        var slower = json.writeValueAsString(direct);
        maps(POI,GATE,TRIP + "," + slower);
        var result = service.estimate(new Request(q.destination(),q.selected(),q.day(),q.departure(),"changes",true,
                q.origins(),1800,true),1L).items().getFirst();
        assertEquals(1800,result.route().seconds());
        assertEquals(1,result.route().transfers());
        maps(POI,GATE,TRIP + "," + slower);
        var free = service.estimate(new Request(q.destination(),q.selected(),q.day(),q.departure(),"changes",true,
                q.origins()),1L).items().getFirst();
        assertEquals(1801,free.route().seconds());
        assertEquals(0,free.route().transfers());
    }

    private static Request limits(Integer transfers, Integer meters, Integer walkSeconds, Integer metroLine) {
        var q = query();
        return new Request(q.destination(), q.selected(), q.day(), q.departure(), "fast", true,
                q.origins(), 1800, false, transfers, meters, walkSeconds, metroLine);
    }

    @Test void verifyExactWalkAndTransferBoundsAgainstTheSameCandidate() {
        var metro = TRIP.replace("示例一号线","地铁1号线");
        var direct = (tools.jackson.databind.node.ObjectNode)json.readTree(metro);
        ((tools.jackson.databind.node.ArrayNode)direct.path("segments")).remove(1);
        var directTrip = json.writeValueAsString(direct);
        var tooFar = directTrip.replace("\"walking_distance\":200","\"walking_distance\":201").replace("1800","1200");
        var tooLong = directTrip.replace("170","171").replace("1800","1100");
        var indirect = metro.replace("1800","1000");
        maps(POI, GATE, String.join(",",tooFar,tooLong,indirect,directTrip));
        var answer = service.estimate(limits(0,200,170,1),1L).items().getFirst();
        assertEquals("OK",answer.status());
        assertEquals(1800,answer.route().seconds());
        assertEquals(0,answer.route().transfers());
        maps(POI,GATE,String.join(",",tooFar,tooLong,indirect));
        assertEquals("NO_VERIFIED_ROUTE",service.estimate(limits(0,200,170,1),1L).items().getFirst().status());
        maps(POI,GATE,metro);
        assertEquals(1,service.estimate(limits(1,200,170,1),1L).items().getFirst().route().transfers());
    }

    @Test void incompleteWalkingEvidenceAndWrongLinesCannotPassTheFilter() {
        var metro = TRIP.replace("示例一号线","地铁1号线");
        for (String option : List.of(metro.replace("地铁1号线","地铁11号线"),
                metro.replace("\"walking_distance\":200,",""),
                metro.replace("\"cost\":{\"duration\":\"170\"},",""),
                metro.replace("地铁1号线","地铁1号线支线"))) {
            maps(POI,GATE,option);
            assertEquals("NO_VERIFIED_ROUTE",service.estimate(limits(1,200,170,1),1L).items().getFirst().status());
        }
        var missingTime = metro.replace("\"cost\":{\"duration\":\"170\"},","");
        maps(POI,GATE,missingTime);
        assertEquals("OK",service.estimate(limits(1,200,null,1),1L).items().getFirst().status());
    }

    @Test void allWalkingSegmentsCountAndBadBoundsStopBeforeExternalReads() {
        var metro = TRIP.replace("示例一号线","地铁1号线");
        var more = metro.replace("{\"bus\":{\"buslines\":[{\"name\":\"示例公交\"",
            "{\"walking\":{\"cost\":{\"duration\":\"1\"},\"distance\":\"1\"},\"bus\":{\"buslines\":[{\"name\":\"示例公交\"");
        for(var invalid : List.of(limits(-1,null,null,null),limits(11,null,null,null),
                limits(null,-10,null,null),limits(null,20001,null,null),limits(null,null,7201,null),
                limits(null,null,null,0),limits(null,null,null,100))){
            assertThrows(RuntimeException.class,()->service.estimate(invalid,1L));
        }
        verifyNoInteractions(http);
        maps(POI,GATE,more);
        assertEquals("NO_VERIFIED_ROUTE",service.estimate(limits(null,null,170,1),1L).items().getFirst().status());
        maps(POI,GATE,more);
        assertEquals("OK",service.estimate(limits(null,null,171,1),1L).items().getFirst().status());
    }

    @Test void roundTemporaryEntranceAndDestinationToThePermittedPrecision(){
        maps(POI.replace("120.000001","120.00000189"),GATE.replace("30.000003","30.00000318"),TRIP);
        assertEquals("OK",service.estimate(query(),1L).items().getFirst().status());
        verify(http).read(eq(TRANSIT),argThat(m -> "120.000003,30.000003".equals(m.get("origin"))
                && "120.000002,30.000001".equals(m.get("destination"))));
    }

    @Test void ratesAndTimeoutsUseOnlyConstantCodes() {
        var pacer=new TransitHttp.Pacer(300);
        assertEquals(0,pacer.reserve(100));
        assertEquals(TimeUnit.MILLISECONDS.toNanos(300),pacer.reserve(100));
        assertEquals(TimeUnit.MILLISECONDS.toNanos(599),pacer.reserve(1000100));
        assertEquals(0,pacer.reserve(TimeUnit.SECONDS.toNanos(3)));
        assertEquals(TransitHttp.Problem.RATE,TransitHttp.classify("10021"));
        assertEquals(TransitHttp.Problem.QUOTA,TransitHttp.classify("10003"));
        assertEquals(TransitHttp.Problem.PERMISSION,TransitHttp.classify("10012"));
        assertEquals(TransitHttp.Problem.PROVIDER,TransitHttp.classify("secret input"));
    }

    @Test void rejectHanAddressBeforeProviderEvenOnDirectCallback() {
        assertEquals("UNKNOWN",service.resolve(new Query("测试路十八号","")).status());
        assertEquals("UNKNOWN",service.resolve(new Query("花园三十六号楼","")).status());
        verifyNoInteractions(http);
    }

    @Test void chunkedLimitInterruptsBeforeAccumulatingTheWholeBody(){
        var b=new TransitHttp.BoundedBody();
        var sub=mock(Flow.Subscription.class);
        b.onSubscribe(sub);
        b.onNext(List.of(ByteBuffer.allocate(512*1024)));
        b.onNext(List.of(ByteBuffer.allocate(257*1024)));
        verify(sub).cancel();
        assertThrows(CompletionException.class,()->b.getBody().toCompletableFuture().join());
    }

    @Test void publicServiceIdentityAndModeMustBothAgree() {
        String canonical = TRIP.replace("示例一号线","地铁1号线");
        for (String option : List.of(
                canonical.replace("地铁线路","非地铁线路"),
                canonical.replace("地铁线路","公交线路"),
                canonical.replace("地铁线路",""),
                canonical.replace("北--南","北--南--西"),
                canonical.replace("北--南","--南"),
                canonical.replace("北--南","北--"),
                canonical.replace("北--南","支线"),
                canonical.replace("地铁1号线","直达地铁1号线"))) {
            maps(POI,GATE,option);
            assertEquals("NO_VERIFIED_ROUTE",
                    service.estimate(limits(1,200,170,1),1L).items().getFirst().status());
        }
        maps(POI,GATE,canonical.replace("(北--南)","（北--南）"));
        var leg=service.estimate(limits(1,200,170,1),1L).items().getFirst().route().legs().get(1);
        assertEquals("地铁1号线",leg.line());
        assertEquals("南",leg.direction());
    }
}
