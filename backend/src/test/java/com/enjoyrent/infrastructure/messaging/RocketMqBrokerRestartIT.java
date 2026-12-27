package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.fixture.LocalBroker;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.apache.rocketmq.client.consumer.DefaultLitePullConsumer;
import org.apache.rocketmq.client.consumer.store.ReadOffsetType;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageClientIDSetter;
import org.apache.rocketmq.common.message.MessageQueue;
import org.junit.jupiter.api.Test;

/** 由 Test-RocketMqRestart.ps1 分两次启动。第二个 JVM 无发送端，不保存或重置本地消费进度。 */
class RocketMqBrokerRestartIT {
    private static final String NAMESRV = LocalBroker.NAMESERVER;
    private static final String TAG = "PERSISTENCE_CHECK";
    private final String prefix = isolatedPrefix();
    private final String topic = prefix + "-notice";

    /** 只接受脚本生成的独立主题前缀，避免测试消息和消费位点写入业务命名空间。 */
    private static String isolatedPrefix() {
        String prefix = System.getenv("WORKFLOW_TEST_TOPIC");
        if (prefix == null || !prefix.matches("enjoy-rent-accept-[0-9a-f]{16}")) {
            throw new IllegalStateException("需要脚本创建的独立测试主题");
        }
        return prefix;
    }

    /** 在空队列依次发送两条消息，只消费并提交第一条，保留第二条回执供重启后比对。 */
    @Test
    void beforeRestart() throws Exception {
        var producer = new DefaultMQProducer(prefix + "-probe");
        producer.setNamesrvAddr(NAMESRV);
        producer.setRetryTimesWhenSendFailed(0);
        producer.start();
        try {
            var queues = producer.fetchPublishMessageQueues(topic);
            assertThat(queues).containsExactly(new MessageQueue(topic, LocalBroker.BROKER_NAME, 0));
            var queue = queues.getFirst();
            assertThat(producer.maxOffset(queue)).isZero();
            String first = send(producer, queue, 0);
            String second = send(producer, queue, 1);
            assertThat(second).isNotBlank().isNotEqualTo(first);
            await().atMost(Duration.ofSeconds(10)).until(() -> producer.maxOffset(queue) == 2);
            consumeOne(0, first);
            System.out.println("BROKER_RESTART_PROBE_ACK=" + second);
        } finally {
            producer.shutdown();
        }
    }

    /** 用全新进程按原消费组的已提交位点读取第二条消息，并核对重启前保存的回执。 */
    @Test
    void afterRestart() throws Exception {
        String receipt = System.getProperty("test.mq.receipt");
        assertThat(receipt).matches("[0-9A-Fa-f]{32,64}");
        consumeOne(1, receipt);
        System.out.println("BROKER_RESTART_PROBE_RECOVERED=" + receipt + " OFFSET=2 BACKLOG=0");
    }

    /** 向指定队列同步发送带序号的探测消息，核实写入状态和队列偏移后返回消息编号。 */
    private String send(DefaultMQProducer producer, MessageQueue queue, int index) throws Exception {
        var result = producer.send(new Message(topic, TAG, key(index), body(index)), queue);
        assertThat(result.getSendStatus()).isEqualTo(SendStatus.SEND_OK);
        assertThat(result.getQueueOffset()).isEqualTo(index);
        return result.getMsgId();
    }

    /** 从服务端记录的进度拉取一条消息，逐项核对元数据、正文和唯一编号，提交后回读新位点。 */
    private void consumeOne(int expectedOffset, String expectedId) throws Exception {
        var consumer = new DefaultLitePullConsumer(prefix + "-inbox");
        consumer.setNamesrvAddr(NAMESRV);
        consumer.setAutoCommit(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setPullBatchSize(1);
        consumer.start();
        try {
            var queue = new MessageQueue(topic, LocalBroker.BROKER_NAME, 0);
            assertThat(consumer.fetchMessageQueues(topic)).containsExactly(queue);
            if (expectedOffset > 0) {
                // 新进程必须从 Broker 找到已提交进度，不能通过 seek 跳过第一条来伪造恢复。
                assertThat(consumer.committed(queue)).isEqualTo((long) expectedOffset);
            }
            consumer.assign(List.of(queue));
            var received = consumer.poll(20_000);
            assertThat(received).hasSize(1);
            var item = received.getFirst();
            assertThat(item.getQueueId()).isZero();
            assertThat(item.getQueueOffset()).isEqualTo(expectedOffset);
            assertThat(item.getTopic()).isEqualTo(topic);
            assertThat(item.getTags()).isEqualTo(TAG);
            assertThat(item.getKeys()).isEqualTo(key(expectedOffset));
            assertThat(item.getBody()).containsExactly(body(expectedOffset));
            assertThat(MessageClientIDSetter.getUniqID(item)).isEqualTo(expectedId);
            consumer.commit(Set.of(queue), true);
            await().atMost(Duration.ofSeconds(10)).until(() ->
                    consumer.getOffsetStore().readOffset(queue, ReadOffsetType.READ_FROM_STORE) == expectedOffset + 1L);
            System.out.println("BROKER_RESTART_COMMITTED_OFFSET=" + consumer.committed(queue));
        } finally {
            consumer.shutdown();
        }
    }

    /** 用本轮前缀和队列序号构造可独立核对的消息键。 */
    private String key(int index) { return prefix + "-" + index; }

    /** 将包含消息键的中文探测正文编码为 UTF-8，供重启前后逐字节比对。 */
    private byte[] body(int index) {
        return ("持久化核验/" + key(index)).getBytes(StandardCharsets.UTF_8);
    }
}
