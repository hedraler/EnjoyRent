package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.fixture.LocalBroker;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.booking.mq.BookingMq;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import static org.mockito.Mockito.mock;

/** 一期故障验收专用子 JVM。在独立库和独立 Topic 上执行正式投递，并在 Broker 确认后的回写入口强制退出。 */
public final class BookingCrashWorker {
    /** 仅允许由验收用例通过专用 JVM 入口调用。 */
    private BookingCrashWorker() {
    }

    /** 从父进程的标准输入取得隔离资源，在指定事件的第一次确认后模拟进程崩溃。 */
    public static void main(String[] args) throws Exception {
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String url = input.readLine();
        String user = input.readLine();
        String password = input.readLine();
        String topic = input.readLine();
        if (!Boolean.getBoolean("enjoyrent.phase1.crashWorker")
                || !url.matches("jdbc:mysql://127[.]0[.]0[.]1:23306/enjoy_rent_wallet_test_[0-9a-f]{32}[?].+")
                || !user.matches("enjoy_rent_test[a-z0-9_]{0,17}")
                || password.isBlank()
                || !topic.matches("enjoy-rent-accept-[0-9a-f]{16}")) {
            throw new IllegalStateException("故障注入只允许使用本次随机测试库及主题");
        }
        var task = new BookingOutbox.Task(Long.parseLong(input.readLine()), Long.valueOf(input.readLine()));
        var source = new DriverManagerDataSource(url, user, password);
        var jdbc = new JdbcTemplate(source);
        var store = new BookingOutbox(jdbc) {
            /** 正式发送已返回 SEND_OK，此时终止独立 JVM，不运行任何回写或退出钩子。 */
            @Override
            public void markSent(Task confirmed) {
                if (!Objects.equals(task, confirmed)) {
                    throw new IllegalStateException("模拟崩溃的事件不匹配");
                }
                Runtime.getRuntime().halt(73);
            }
        };
        var sql = new MessageSqlStep(jdbc, new JdbcTransactionManager(source));
        var clients = new RocketMqClients(new DefaultListableBeanFactory().getBeanProvider(RocketSubscription.class),
                event -> {}, new ObjectMapper());
        var mq = new BookingMq(mock(BookingService.class), sql, clients);
        var producer = new DefaultMQProducer(topic + "-fault-producer");
        producer.setNamesrvAddr(LocalBroker.NAMESERVER);
        producer.setRetryTimesWhenSendFailed(0);
        producer.start();
        try {
            ReflectionTestUtils.setField(clients, "sender", producer);
            ReflectionTestUtils.setField(mq, "noticeTopic", topic + "-notice");
            var delivery = new BookingDelivery(store, sql, mq);
            try {
                delivery.deliver(task);
                throw new IllegalStateException("故障注入未命中 SEND_OK 后的回写");
            } finally {
                delivery.close();
            }
        } finally {
            clients.close();
        }
    }
}
