package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.common.business.DatabaseDialect;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 预约消息后台的数据库步骤执行器。锁冲突后开启新事务重试，等待上限不得泄漏给连接池的下一位调用者。 */
@Component
@Slf4j
public class MessageSqlStep {
    private final DatabaseDialect dialect;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final RetryTemplate retry = new RetryTemplate(RetryPolicy.builder()
            .predicate(MessageSqlStep::lockTimedOut)
            .maxRetries(3)
            .delay(Duration.ofMillis(100))
            .multiplier(2)
            .jitter(Duration.ofMillis(25))
            .maxDelay(Duration.ofMillis(450))
            .timeout(Duration.ofSeconds(8))
            .build());

    /** 后台操作使用独立的短事务，确保退避在事务回滚并释放连接后发生。 */
    public MessageSqlStep(JdbcTemplate jdbc, PlatformTransactionManager manager, DatabaseDialect dialect) {
        this.dialect = dialect;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(3);
    }

    /** 对一个事件的一步 SQL 执行有限重试，保留每次失败的定位信息。 */
    public <T> T run(MessageTask task, String step, Supplier<T> work) {
        AtomicInteger attempts = new AtomicInteger();
        try {
            return retry.invoke(() -> {
                int attempt = attempts.incrementAndGet();
                try {
                    return transaction.execute(status -> withLockBudget(work));
                } catch (RuntimeException failure) {
                    log.warn("OUTBOX_SQL_FAILED aggregateId={} eventId={} step={} attempt={} cause={}",
                            task.aggregateId(), task.key(), step, attempt, failure.getClass().getSimpleName());
                    throw failure;
                }
            });
        } catch (RuntimeException failure) {
            log.error("OUTBOX_SQL_STOPPED aggregateId={} eventId={} kind={} step={} attempts={}",
                    task.aggregateId(), task.key(), task.kind(), step, attempts.get(), failure);
            throw failure;
        }
    }

    /** PG 由事务结束时自动复原，MySQL 在连接归还前显式恢复。 */
    private <T> T withLockBudget(Supplier<T> work) {
        if (dialect.postgres()) {
            jdbc.execute("SET LOCAL lock_timeout = '1s'");
            return work.get();
        }
        return jdbc.execute((ConnectionCallback<T>) connection -> {
            try (var control = connection.createStatement()) {
                control.setQueryTimeout(2);
                int previous;
                try (var setting = control.executeQuery("SELECT @@SESSION.innodb_lock_wait_timeout")) {
                    setting.next();
                    previous = setting.getInt(1);
                }
                if (previous == 1) {
                    return work.get();
                }
                control.execute("SET SESSION innodb_lock_wait_timeout=1");
                try {
                    return work.get();
                } finally {
                    // 即使业务语句用尽事务超时，归还连接前仍需还原会话设置。
                    try {
                        control.execute("SET SESSION innodb_lock_wait_timeout=" + previous);
                    } catch (SQLException restoreFailure) {
                        connection.abort(Runnable::run);
                        throw restoreFailure;
                    }
                }
            }
        });
    }

    /** 只重试可整笔重放的短 SQL 事务，发送 Broker 消息不在重试范围内。 */
    static boolean lockTimedOut(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                for (SQLException error = sql; error != null; error = error.getNextException()) {
                    String state = error.getSQLState();
                    if (error.getErrorCode() == 1205 || "55P03".equals(state)
                            || "40P01".equals(state) || "40001".equals(state)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
