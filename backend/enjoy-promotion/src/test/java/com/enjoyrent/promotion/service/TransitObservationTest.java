package com.enjoyrent.promotion.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.enjoyrent.promotion.service.TransitHttp.Operation.*;

class TransitObservationTest {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final HttpClient client = mock(HttpClient.class);

    private TransitHttp subject(String key) {
        var transport = new TransitHttp(key, new ObjectMapper(), client);
        transport.attachMetrics(meters);
        return transport;
    }

    @SuppressWarnings("unchecked")
    private void respond(int status, String body) throws Exception {
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        when(client.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
    }


    @Test void schedulingTimeComesOutOfTheSameBoundedDeadline() {
        assertEquals(3700L, TransitHttp.requestMillis(true,0));
        assertEquals(2300L, TransitHttp.requestMillis(false,0));
        assertEquals(2100L, TransitHttp.requestMillis(true,3000));
        assertEquals(2100L, TransitHttp.requestMillis(false,3000));
        assertEquals(1L, TransitHttp.requestMillis(true,5099));
        assertEquals(0L, TransitHttp.requestMillis(true,5100));
        assertEquals(0L, TransitHttp.requestMillis(false,6200));
    }

    @Test void onlyTheFirstPlaceRequestHasHandshakeHeadroom() throws Exception {
        var http = subject("synthetic-credential");
        respond(200, "{\"status\":\"1\",\"infocode\":\"10000\"}");
        http.read(PLACE, Map.of());
        http.read(PLACE, Map.of());
        http.read(TRANSIT, Map.of());
        var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(3)).send(requests.capture(), any());
        var sent = requests.getAllValues();
        long first = sent.getFirst().timeout().orElseThrow().toMillis();
        assertTrue(2300 < first && first <= 3700, "cold time must be bounded");
        assertEquals(2300L, sent.get(1).timeout().orElseThrow().toMillis());
        assertEquals(2300L, sent.get(2).timeout().orElseThrow().toMillis());
    }

    @Test void oneHandshakeFailureDoesNotExtendLaterCallsOrRetry() throws Exception {
        var http = subject("synthetic-credential");
        when(client.send(any(HttpRequest.class), any())).thenThrow(new HttpConnectTimeoutException("private"));
        for(int k=0; k<2; k++) {
            var ex = assertThrows(TransitHttp.Unavailable.class, () -> http.read(PLACE, Map.of()));
            assertEquals(TransitHttp.Problem.TIMEOUT, ex.reason);
            assertNull(ex.getCause());
        }
        var requests = org.mockito.ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(2)).send(requests.capture(), any());
        assertEquals(2300L, requests.getAllValues().get(1).timeout().orElseThrow().toMillis());
    }

    @Test void rejectedBeforeSendIsNotAProviderFailure() {
        var http = subject("");
        var ex = assertThrows(TransitHttp.Unavailable.class, () -> http.read(TRANSIT, Map.of()));
        assertEquals(TransitHttp.Problem.CONFIG, ex.reason);
        assertEquals(1, meters.get("enjoyrent.assistant.amap.rejected")
                .tags("reason", "CONFIG", "operation", "TRANSIT").counter().count());
        assertEquals(1, meters.get("enjoyrent.assistant.amap.queue")
                .tags("operation", "TRANSIT", "admission", "REJECTED").timer().count());
        assertNull(meters.find("enjoyrent.assistant.amap.provider").timer());
        verifyNoInteractions(client);
    }

    @Test void sentAndRejectedAreCountedOnceWithFiniteTagValues() throws Exception {
        var http = subject("synthetic-credential");
        respond(200, "{\"status\":\"1\",\"infocode\":\"10000\"}");
        http.read(PLACE, Map.of("keywords", "SyntheticPOI"));
        respond(200, "{\"status\":\"0\",\"infocode\":\"10003\",\"info\":\"unsafe_text\"}");
        var ex = assertThrows(TransitHttp.Unavailable.class, () -> http.read(TRANSIT, Map.of()));
        assertEquals(TransitHttp.Problem.QUOTA, ex.reason);
        assertNull(ex.getCause());
        assertEquals(1, meters.get("enjoyrent.assistant.amap.provider")
                .tags("operation", "PLACE", "outcome", "OK").timer().count());
        assertEquals(1, meters.get("enjoyrent.assistant.amap.provider")
                .tags("operation", "TRANSIT", "outcome", "QUOTA").timer().count());
        Set<String> allowed = Set.of("PLACE","TRANSIT","OK","QUOTA","SENT");
        assertTrue(meters.getMeters().stream().flatMap(m -> m.getId().getTags().stream())
                .allMatch(tag -> allowed.contains(tag.getValue())));
        assertNull(meters.find("enjoyrent.assistant.amap.rejected").counter());
    }

    @Test void timeoutCannotLeakTheUpstreamMessageOrHoldAPermit() throws Exception {
        when(client.send(any(HttpRequest.class), any())).thenThrow(new HttpTimeoutException("private_body"));
        var http = subject("synthetic-credential");
        for (int i = 0; i < 3; i++) {
            var ex = assertThrows(TransitHttp.Unavailable.class, () -> http.read(PLACE, Map.of()));
            assertEquals(TransitHttp.Problem.TIMEOUT, ex.reason);
            assertFalse(ex.getMessage().contains("private_body"));
            assertNull(ex.getCause());
        }
        assertEquals(3, meters.get("enjoyrent.assistant.amap.provider")
                .tags("operation", "PLACE", "outcome", "TIMEOUT").timer().count());
    }
}
