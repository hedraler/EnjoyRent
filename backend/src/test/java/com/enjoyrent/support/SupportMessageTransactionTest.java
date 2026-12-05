package com.enjoyrent.support;

import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.support.event.ConversationChanged;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 留言事务事件测试，验证消息确认结果稳定、重复请求不重复通知及事务回滚不推送。
 * 使用Spring事务代理和无外部资源的事务管理器，SQL访问由替身提供，不启动后端或连接数据库。
 */
@SpringJUnitConfig(SupportMessageTransactionTest.Config.class)
class SupportMessageTransactionTest {
    @Autowired SupportService service;
    @Autowired BusinessStore db;
    @Autowired Probe probe;
    @Autowired PlatformTransactionManager transactions;
    private final UUID requestId = UUID.randomUUID();
    private final BusinessActor actor = new BusinessActor(42, Set.of("ROLE_TENANT"));
    private final Row saved = new Row(Map.of("id", 10L, "conversation_id", 7L, "sender_user_id", 42L,
            "body", "你好", "created_at", Timestamp.from(Instant.parse("2026-11-23T08:00:00Z"))));

    /** 准备会话归属、生成的消息和通知写入结果。 */
    @BeforeEach
    void setup() {
        db = AopTestUtils.getUltimateTargetObject(db);
        reset(db);
        probe.events.clear();
        when(db.one("SELECT c.* FROM conversation c WHERE " + ChatAccess.ID + " AND " + ChatAccess.MEMBER + " FOR UPDATE",
                7L, 7L, 42L, "PERSONAL", 42L, "PERSONAL"))
                .thenReturn(new Row(Map.of("id", 7L, "user_low", 42L, "user_high", 77L, "low_scope","PERSONAL","high_scope","OWNER")));
        when(db.insert("INSERT INTO consultation_message(conversation_id,sender_user_id,body,request_id) VALUES(?,?,?,?)",
                7L, 42L, "你好", requestId.toString())).thenReturn(10L);
        when(db.one("SELECT * FROM consultation_message WHERE id=?", 10L)).thenReturn(saved);
    }

    /** 提交成功后才触发推送事件，事件接收人来自服务端会话关系。 */
    @Test
    void eventIsDeliveredOnlyAfterCommit() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            var result = service.send(7, new SupportContracts.Send(" 你好 ", requestId), actor);
            assertThat(result.id()).isEqualTo(10);
            assertThat(probe.events).isEmpty();
        });
        assertThat(probe.events).hasSize(1);
        assertThat(probe.events.getFirst().firstUserId()).isEqualTo(42);
        assertThat(probe.events.getFirst().secondUserId()).isEqualTo(77);
    }

    /** 外层事务回滚时，已发布的事件也不会进入提交后推送。 */
    @Test
    void rollbackDoesNotPushMessage() {
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            service.send(7, new SupportContracts.Send("你好", requestId), actor);
            throw new IllegalStateException("rollback fixture");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(probe.events).isEmpty();
    }

    /** UUID重试返回首次结果，改动正文复用UUID会失败且不会新增通知或推送。 */
    @Test
    void duplicateSendReturnsOriginalWithoutNewPush() {
        var original = service.send(7, new SupportContracts.Send("你好", requestId), actor);
        when(db.one("SELECT * FROM consultation_message WHERE sender_user_id=? AND request_id=?", 42L, requestId.toString()))
                .thenReturn(saved);
        assertThat(service.send(7, new SupportContracts.Send("你好", requestId), actor)).isEqualTo(original);
        assertThatThrownBy(() -> service.send(7, new SupportContracts.Send("其他内容", requestId), actor))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(probe.events).hasSize(1);
        verify(db, times(1)).insert(startsWith("INSERT INTO consultation_message"), any(Object[].class));
        verify(db, times(1)).insert(startsWith("INSERT INTO notification"), any(Object[].class));
    }

    /** 测试组件配置，仅加载留言服务及本地事务事件基础设施。 */
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Config {
        /** 提供没有数据库副作用的SQL访问替身。 */
        @Bean BusinessStore store() { return mock(BusinessStore.class); }

        /** 使用真实留言服务和事件发布器构造事务代理。 */
        @Bean SupportService service(BusinessStore db, ApplicationEventPublisher events) {
            return new SupportService(db, mock(PromotionService.class), mock(BookingService.class), mock(LeaseService.class),
                    mock(FileReferenceValidator.class), JsonMapper.builder().build(), events);
        }

        /** 注册记录提交后事件的测试接收器。 */
        @Bean Probe probe() { return new Probe(); }

        /** 注册仅支持事务同步回调的测试事务管理器。 */
        @Bean PlatformTransactionManager transactions() { return new LocalTransactions(); }
    }

    /** 记录真正触发的提交后事件。 */
    static class Probe {
        private final List<ConversationChanged> events = new ArrayList<>();

        /** 保存提交成功的咨询事件。 */
        @TransactionalEventListener
        public void committed(ConversationChanged event) { events.add(event); }
    }

    /** 为事务事件测试提供提交和回滚边界，不持有外部资源。 */
    static class LocalTransactions extends AbstractPlatformTransactionManager {
        /** 使用线程绑定的标记判断服务是否加入已有测试事务。 */
        private final ThreadLocal<Boolean> active = ThreadLocal.withInitial(() -> false);

        /** 返回本地事务状态。 */
        @Override protected Object doGetTransaction() { return active.get(); }

        /** 判断同线程是否已开启外层事务。 */
        @Override protected boolean isExistingTransaction(Object transaction) { return Boolean.TRUE.equals(transaction); }

        /** 开启当前线程的本地测试事务。 */
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { active.set(true); }

        /** 提交由父类触发同步回调，不执行外部写入。 */
        @Override protected void doCommit(DefaultTransactionStatus status) { }

        /** 回滚由父类取消提交后回调，不执行外部写入。 */
        @Override protected void doRollback(DefaultTransactionStatus status) { }

        /** 清理当前线程的测试事务标记。 */
        @Override protected void doCleanupAfterCompletion(Object transaction) { active.remove(); }
    }
}
