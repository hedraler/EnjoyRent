package com.enjoyrent.infrastructure.cache;

import java.net.URI;
import java.net.http.WebSocket;
import java.util.Map;
import java.util.concurrent.*;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.assertThat;

final class Phase4ChatSocket implements WebSocket.Listener, AutoCloseable {
    private final PropertyCacheHttpIT.Node node;
    private final BlockingQueue<JsonNode> events=new LinkedBlockingQueue<>();
    private final StringBuilder buffer=new StringBuilder();
    private final java.util.Set<String> received=ConcurrentHashMap.newKeySet();
    private final java.util.Set<Long> messageIds=ConcurrentHashMap.newKeySet();
    private final WebSocket socket;
    Phase4ChatSocket(PropertyCacheHttpIT.Node node,String token,String scope) throws Exception {
        this.node=node;
        socket=node.http.newWebSocketBuilder().header("Origin","http://localhost:5173")
                .buildAsync(URI.create(node.base.replace("http:","ws:")+"/ws/conversations"),this).get(10,TimeUnit.SECONDS);
        send(Map.of("type","AUTH","accessToken",token,"workspace",scope));
        take("AUTHENTICATED");
    }
    void send(Object command) { socket.sendText(node.json.writeValueAsString(command),true).join(); }
    @Override public CompletionStage<?> onText(WebSocket ws,CharSequence text,boolean last) {
        buffer.append(text);
        if(last) {
            var frame=node.json.readTree(buffer.toString());
            received.add(frame.path("data").path("type").asText());
            if (frame.path("data").path("type").asText().equals("NEW_MESSAGE"))
                messageIds.add(frame.path("data").path("message").path("id").asLong());
            events.add(frame);
            buffer.setLength(0);
        }
        ws.request(1);
        return CompletableFuture.completedFuture(null);
    }
    @Override public CompletionStage<?> onClose(WebSocket ws,int code,String reason) {
        events.add(node.json.valueToTree(Map.of("data",Map.of("type","CLOSED","code",code))));
        return CompletableFuture.completedFuture(null);
    }
    JsonNode take(String type) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        while(true) {
            var frame=events.poll(Math.max(1,end-System.nanoTime()),TimeUnit.NANOSECONDS);
            assertThat(frame).as("expected WebSocket %s",type).isNotNull();
            var data=frame.path("data");
            if(type.equals(data.path("type").asText())) return data;
            assertThat(data.path("type").asText()).as(frame.toString()).isNotIn("ERROR","CLOSED");
        }
    }
    void assertNoMessage() throws Exception {
        send(Map.of("type","PING"));
        while(true) {
            var frame=events.poll(5,TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            String type=frame.path("data").path("type").asText();
            if(type.equals("PONG")) {
                assertThat(received).doesNotContain("NEW_MESSAGE","CONVERSATION_READ");
                return;
            }
            assertThat(type).isNotIn("NEW_MESSAGE","CONVERSATION_READ");
        }
    }
    @Override public void close() { socket.abort(); }
    boolean seen(long id) { return messageIds.contains(id); }
}
