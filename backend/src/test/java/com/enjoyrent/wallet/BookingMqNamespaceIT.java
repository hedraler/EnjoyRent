package com.enjoyrent.wallet;

import org.apache.rocketmq.client.ClientConfig;
import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.impl.MQClientAPIImpl;
import org.apache.rocketmq.client.impl.factory.MQClientInstance;
import org.apache.rocketmq.common.TopicConfig;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Script-only alternative to docker exec. Every broker operation addresses one name in this run. */
class BookingMqNamespaceIT {
    private static final String BROKER = System.getProperty("test.mq.broker", "127.0.0.1:10911");
    private static final String NAMESRV = System.getProperty("test.mq.namesrv", "127.0.0.1:9876");
    private static final long TIMEOUT = 5_000;

    @Test void manageIsolatedTopics() throws Exception {
        String prefix = System.getenv("WORKFLOW_TEST_TOPIC");
        if (prefix == null || !prefix.matches("enjoy-rent-accept-[0-9a-f]{16}"))
            throw new IllegalArgumentException("需要本轮随机主题");
        var groups = List.of(prefix + "-consumer", prefix + "-inbox");
        var topics = new ArrayList<>(List.of(prefix, prefix + "-notice"));
        for (String group : groups) {
            topics.add("%RETRY%" + group);
            topics.add("%DLQ%" + group);
        }
        var config = new ClientConfig();
        config.setNamesrvAddr(NAMESRV);
        config.setVipChannelEnabled(false);
        var api = new MQClientInstance(config, 0, prefix + "-admin").getMQClientAPIImpl();
        api.start();
        try {
            String operation = System.getProperty("booking.test.namespace");
            if ("prepare".equals(operation)) {
                assertAbsent(api, topics, groups);
                try {
                    create(api, prefix, "DELAY");
                    create(api, prefix + "-notice", "NORMAL");
                } catch (Exception failure) {
                    try { clean(api, topics, groups); }
                    catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
            } else if ("clean".equals(operation)) {
                clean(api, topics, groups);
            } else {
                throw new IllegalArgumentException("缺少脚本操作");
            }
        } finally {
            api.shutdown();
        }
    }

    private void create(MQClientAPIImpl api, String name, String type) throws Exception {
        var config = new TopicConfig(name);
        config.setReadQueueNums(1);
        config.setWriteQueueNums(1);
        config.setAttributes(Map.of("+message.type", type));
        api.createTopic(BROKER, "TBW102", config, TIMEOUT);
        if (!type.equals(api.getTopicConfig(BROKER, name, TIMEOUT).getAttributes().get("message.type")))
            throw new IllegalStateException("Broker 主题类型不符 " + name);
    }

    private void clean(MQClientAPIImpl api, List<String> topics, List<String> groups) throws Exception {
        for (String topic : topics) {
            if (brokerHasTopic(api, topic)) api.deleteTopicInBroker(BROKER, topic, TIMEOUT);
            if (hasRoute(api, topic)) api.deleteTopicInNameServer(NAMESRV, "EnjoyRentCluster", topic, TIMEOUT);
        }
        for (String group : groups) api.deleteSubscriptionGroup(BROKER, group, true, TIMEOUT);
        assertAbsent(api, topics, groups);
        System.out.println("BOOKING_MQ_TOPIC_ROUTES_AND_GROUP_OFFSETS_REMAINING=0");
    }

    private void assertAbsent(MQClientAPIImpl api, List<String> topics, List<String> groups) throws Exception {
        for (String topic : topics) {
            if (brokerHasTopic(api, topic) || hasRoute(api, topic))
                throw new IllegalStateException("随机主题已存在 " + topic);
        }
        for (String group : groups) {
            if (!api.queryTopicsByConsumer(BROKER, group, TIMEOUT).getTopicList().isEmpty())
                throw new IllegalStateException("随机消费组的偏移量仍存在 " + group);
        }
    }

    private boolean brokerHasTopic(MQClientAPIImpl api, String topic) throws Exception {
        try { api.getTopicStatsInfo(BROKER, topic, TIMEOUT); return true; }
        catch (MQBrokerException e) {
            if (e.getResponseCode() == ResponseCode.TOPIC_NOT_EXIST) return false;
            throw e;
        }
    }

    private boolean hasRoute(MQClientAPIImpl api, String topic) throws Exception {
        try { api.getTopicRouteInfoFromNameServer(topic, TIMEOUT, false); return true; }
        catch (MQClientException e) {
            if (e.getResponseCode() == ResponseCode.TOPIC_NOT_EXIST) return false;
            throw e;
        }
    }
}
