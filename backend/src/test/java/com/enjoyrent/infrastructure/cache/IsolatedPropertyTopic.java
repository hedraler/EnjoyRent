package com.enjoyrent.infrastructure.cache;

import org.apache.rocketmq.client.ClientConfig;
import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.impl.MQClientAPIImpl;
import org.apache.rocketmq.client.impl.factory.MQClientInstance;
import org.apache.rocketmq.common.TopicConfig;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The broker, retry routes and consumer offsets belong exclusively to this test namespace. */
final class IsolatedPropertyTopic implements AutoCloseable {
    final String topic = "enjoy-rent-property-it-" + UUID.randomUUID();
    final String group = topic + "-bloom";
    final String namesrv = System.getProperty("property.it.namesrv", "127.0.0.1:9876");
    final String broker = System.getProperty("property.it.broker", "127.0.0.1:10911");
    private final String cluster = System.getProperty("property.it.cluster", "EnjoyRentCluster");
    private final List<String> routes;
    private final List<String> groups;
    private final MQClientAPIImpl api;

    IsolatedPropertyTopic() throws Exception {
        this("NORMAL", "bloom");
    }

    String group(String suffix) { return topic + "-" + suffix; }

    long timerMaxDelaySeconds() throws Exception {
        String configured = api.getBrokerConfig(broker, 5000).getProperty("timerMaxDelaySec");
        return Long.parseLong(java.util.Objects.requireNonNull(configured, "Broker timerMaxDelaySec"));
    }

    IsolatedPropertyTopic(String messageType, String... suffixes) throws Exception {
        groups = java.util.Arrays.stream(suffixes).map(this::group).distinct().toList();
        routes = new java.util.ArrayList<>(List.of(topic));
        groups.forEach(g -> { routes.add("%RETRY%" + g); routes.add("%DLQ%" + g); });
        var config = new ClientConfig();
        config.setNamesrvAddr(namesrv);
        config.setVipChannelEnabled(false);
        api = new MQClientInstance(config, 0, topic + "-admin").getMQClientAPIImpl();
        api.start();
        boolean owned = false;
        try {
            verifyAbsent();
            owned = true;
            var tc = new TopicConfig(topic);
            tc.setReadQueueNums(1);
            tc.setWriteQueueNums(1);
            tc.setAttributes(Map.of("+message.type", messageType));
            api.createTopic(broker, "TBW102", tc, 5000);
        } catch (Exception e) {
            if (owned) {
                try { close(); } catch (Exception cleanup) { e.addSuppressed(cleanup); }
            } else api.shutdown();
            throw e;
        }
    }

    private boolean hasTopic(String name) throws Exception {
        try { api.getTopicStatsInfo(broker, name, 5000); return true; }
        catch (MQBrokerException e) {
            if (e.getResponseCode() == ResponseCode.TOPIC_NOT_EXIST) return false;
            throw e;
        }
    }

    private boolean hasRoute(String name) throws Exception {
        try { api.getTopicRouteInfoFromNameServer(name, 5000, false); return true; }
        catch (MQClientException e) {
            if (e.getResponseCode() == ResponseCode.TOPIC_NOT_EXIST) return false;
            throw e;
        }
    }

    private void verifyAbsent() throws Exception {
        for (String name : routes) if (hasTopic(name) || hasRoute(name))
            throw new IllegalStateException("Unreleased test topic " + name);
        for (String g : groups) if (!api.queryTopicsByConsumer(broker, g, 5000).getTopicList().isEmpty())
            throw new IllegalStateException("Unreleased test consumer offsets " + g);
    }

    @Override public void close() throws Exception {
        try {
            for (String name : routes) {
                if (hasTopic(name)) api.deleteTopicInBroker(broker, name, 5000);
                if (hasRoute(name)) api.deleteTopicInNameServer(namesrv, cluster, name, 5000);
            }
            for (String g : groups) api.deleteSubscriptionGroup(broker, g, true, 5000);
            verifyAbsent();
            System.out.println("PROPERTY_EVENT_TEST_ROUTES_AND_OFFSETS_REMAINING=0");
        } finally { api.shutdown(); }
    }
}
