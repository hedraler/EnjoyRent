package com.enjoyrent.infrastructure.messaging;

import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.common.business.DatabaseDialect;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.junit.jupiter.api.Assertions.*;

class PostgresMessageStepIT {
    @Test
    @EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
    @EnabledIfEnvironmentVariable(named="ER_PG_TRADE_PASSWORD",matches=".+")
    void transactionRestoresSessionAndReplaysOnlyFailedSql() {
        String url="jdbc:postgresql://127.0.0.1:"+System.getenv("MS_PG_PORT")+"/ms_exercise_trade?sslmode=disable";
        try (var source=new SingleConnectionDataSource(url,"ms_exercise_trade",System.getenv("ER_PG_TRADE_PASSWORD"),true)) {
            var jdbc=new JdbcTemplate(source);
            var sql=new MessageSqlStep(jdbc,new DataSourceTransactionManager(source),
                    new DatabaseDialect(url,"exercise","trade"));
            jdbc.execute("SET lock_timeout='4s'");
            var attempts=new AtomicInteger();
            long committed=sql.run(new BookingOutbox.Task(1,null),"verify",()->{
                assertEquals("1s",jdbc.queryForObject("SHOW lock_timeout",String.class));
                if (attempts.incrementAndGet()==1) {
                    jdbc.execute("DO $$ BEGIN RAISE EXCEPTION USING ERRCODE='55P03'; END $$");
                }
                return jdbc.queryForObject("SELECT 1",Long.class);
            });
            assertEquals(1L,committed);
            assertEquals(2,attempts.get());
            assertEquals("4s",jdbc.queryForObject("SHOW lock_timeout",String.class));
        }
    }
}
