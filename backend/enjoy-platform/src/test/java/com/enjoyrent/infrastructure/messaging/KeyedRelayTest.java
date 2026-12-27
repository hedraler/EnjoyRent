package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.infrastructure.messaging.DomainOutbox.Channel;
import com.enjoyrent.infrastructure.messaging.DomainOutbox.Fact;
import java.time.Instant;
import java.util.*;
import org.apache.rocketmq.common.message.MessageQueue;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class KeyedRelayTest {
    private List<MessageQueue> queues() {
        var queues=new ArrayList<MessageQueue>();
        for(int i=0;i<4;i++)queues.add(new MessageQueue("erms-exercise-facts","broker",i));
        return queues;
    }

    @Test void brokerEnumerationOrderDoesNotChangeRouting() {
        var routes=queues();
        var seen=new HashSet<Integer>();
        for(int k=0;k<96;k++){
            var key=new KeyedRelay.Key("user","USER",k,"").stream();
            var selected=RocketMqClients.partition(routes,key);
            Collections.rotate(routes,1);
            assertEquals(selected,RocketMqClients.partition(routes,key));
            seen.add(selected.getQueueId());
        }
        assertEquals(Set.of(0,1,2,3),seen);
    }

    @Test void incompleteOrInconsistentRouteBlocksPublication() {
        var routes=queues();
        assertThrows(IllegalStateException.class,()->RocketMqClients.partition(routes.subList(1,4),"stream"));
        routes.getLast().setQueueId(1);
        assertThrows(IllegalStateException.class,()->RocketMqClients.partition(routes,"stream"));
        routes.getLast().setQueueId(3);
        routes.getLast().setBrokerName("another");
        assertThrows(IllegalStateException.class,()->RocketMqClients.partition(routes,"stream"));
    }

    @Test void independentTimersDoNotBlockIncrementalActions() {
        var key=new KeyedRelay.Key("trade","BOOKING",1L,"");
        var now=Instant.now();
        var timer=new Fact("trade","due","expire",2,"BOOKING",1,5L,now,null,Channel.WORKFLOW,now,"trace");
        var change=new Fact("trade","change","changed",2,"BOOKING",1,20L,now,null,Channel.FACT,null,"trace");
        assertEquals(key,KeyedRelay.Key.from(change));
        assertNotEquals(key.stream(),KeyedRelay.Key.from(timer).stream());
        assertNotEquals(key.stream(),new KeyedRelay.Key("wallet","BOOKING",1,"").stream());
        assertNotEquals(key.stream(),new KeyedRelay.Key("trade","BOOKING",2,"").stream());
    }
}
