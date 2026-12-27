package com.enjoyrent.infrastructure.messaging;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MessageSqlStepTest {
    @Test void retryOnlyDatabaseConflicts() {
        for (String state : new String[]{"55P03","40P01","40001"}) {
            assertTrue(MessageSqlStep.lockTimedOut(new RuntimeException(new SQLException("retry",state))));
        }
        assertFalse(MessageSqlStep.lockTimedOut(new SQLException("invalid input","23505")));
        assertFalse(MessageSqlStep.lockTimedOut(new SQLException("disconnected","08006")));
        assertTrue(MessageSqlStep.lockTimedOut(new SQLException("lock wait","HY000",1205)));
    }
}
