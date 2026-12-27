package com.enjoyrent.migration;

import com.enjoyrent.booking.service.TradeFacts;
import com.enjoyrent.common.business.*;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
class PostgresTradeGuardIT {
    @Test void existingGuardStaysLockedUntilTransactionEnds() throws SQLException {
        int port=Integer.parseInt(System.getenv("MS_PG_PORT"));
        String url="jdbc:postgresql://127.0.0.1:"+port+"/ms_exercise_trade?sslmode=disable&stringtype=unspecified";
        var ds=new DriverManagerDataSource(url,"ms_exercise_trade",System.getenv("ER_PG_TRADE_PASSWORD"));
        var jdbc=new JdbcTemplate(ds);
        var db=new BusinessStore(jdbc,new DatabaseDialect(url,"exercise","trade"));
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        var facts=new TradeFacts(db,mock(OperationAudit.class));
        long subject=ThreadLocalRandom.current().nextLong(1L<<52,1L<<53);
        jdbc.update("INSERT INTO trade_guard(kind,subject) VALUES('UNIT',?)",subject);
        try(var concurrent=ds.getConnection();
            var lock=concurrent.prepareStatement(
                   "SELECT subject FROM trade_guard WHERE kind='UNIT' AND subject=? FOR UPDATE NOWAIT")){
            lock.setLong(1,subject);
            tx.executeWithoutResult(st->{
                facts.lockUnit(subject);
                var conflict=assertThrows(SQLException.class,lock::executeQuery);
                assertEquals("55P03",conflict.getSQLState());
                st.setRollbackOnly();
            });
            try(var row=lock.executeQuery()){
                assertTrue(row.next());
                assertEquals(subject,row.getLong(1));
            }
        } finally {
            jdbc.update("DELETE FROM trade_guard WHERE kind='UNIT' AND subject=?",subject);
        }
    }
}
