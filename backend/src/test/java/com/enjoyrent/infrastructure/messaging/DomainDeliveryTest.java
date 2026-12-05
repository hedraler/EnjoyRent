package com.enjoyrent.infrastructure.messaging;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DomainDeliveryTest {
    @Test void recoveryRevisitsLowKeysWhenNewWritesContinueAndSkipsABrokenRow() {
        var outbox=mock(DomainOutbox.class);
        var clients=mock(RocketMqClients.class);
        var json=new ObjectMapper();
        var delivery=new DomainDelivery(outbox,clients,json);
        ReflectionTestUtils.setField(delivery,"windowSeconds",86400);
        when(clients.isReady()).thenReturn(true);
        when(outbox.highWatermark()).thenReturn(66L,1000L);
        var first=LongStream.rangeClosed(2,65).mapToObj(id -> new DomainOutbox.Pointer(id,"key"+id)).toList();
        when(outbox.pending(eq(0L),eq(66L),any(Instant.class))).thenReturn(first);
        when(outbox.pending(eq(65L),eq(66L),any(Instant.class))).thenReturn(List.of(new DomainOutbox.Pointer(66,"key66")));
        when(outbox.pending(eq(0L),eq(1000L),any(Instant.class))).thenReturn(List.of(new DomainOutbox.Pointer(1,"newly-due")));
        when(outbox.load(anyString(),eq(false))).thenAnswer(call -> {
            String key=call.getArgument(0);
            if (key.equals("key2")) throw new IllegalStateException("malformed fixture");
            var fact=new DomainOutbox.Fact(key,"TEST","POST",1L,1L,json.createObjectNode(),DomainOutbox.Channel.POST,null);
            return new DomainOutbox.Pending(1,fact,true);
        });
        try {
            await().atMost(5,TimeUnit.SECONDS).untilAsserted(() -> {
                delivery.recover();
                verify(outbox,atLeastOnce()).load("newly-due",false);
            });
            verify(outbox).pending(eq(65L),eq(66L),any(Instant.class));
            verify(outbox).load("key65",false);
            verify(outbox).load("key66",false);
        } finally { delivery.close(); }
    }
}
