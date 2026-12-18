package com.enjoyrent.wallet;

import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** 同一事务连接上的真实 MySQL 会话计数，不统计其他测试或后台线程。 */
public final class QueryBudget {
    /** 禁止实例化只提供查询次数断言的工具类。 */
    private QueryBudget() {}

    /** 在同一只读事务内执行查询，断言 SELECT 增量至少一次且不超过指定上限，并返回查询结果。 */
    public static <T> T read(JdbcTemplate jdbc, PlatformTransactionManager manager, int maxSelects, Supplier<T> query) {
        var transaction=new TransactionTemplate(manager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction.execute(status->{
            long before=selects(jdbc);
            T result=query.get();
            long used=selects(jdbc)-before;
            assertThat(used).as("MySQL SELECT 次数上限 %s",maxSelects).isBetween(1L,(long)maxSelects);
            return result;
        });
    }

    /** 读取当前 MySQL 会话累计执行的 SELECT 次数，避免其他并发连接影响统计。 */
    private static long selects(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'",(rs,n)->rs.getLong(2));
    }
}
