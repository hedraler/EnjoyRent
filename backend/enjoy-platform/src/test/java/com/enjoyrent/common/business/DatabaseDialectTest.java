package com.enjoyrent.common.business;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseDialectTest {
    private DatabaseDialect postgres(String host,String environment,String options) {
        return new DatabaseDialect("jdbc:postgresql://"+host+":5432/ms_"+environment+"_trade?"+options,
                environment,"trade");
    }

    @Test void validatesTheSingleEffectiveTlsMode() {
        assertTrue(postgres("127.0.0.1","exercise","sslmode=disable").postgres());
        assertTrue(postgres("pg.internal","prod","sslmode=verify-full&connectTimeout=3&options=-c%20TimeZone%3DUTC").postgres());
        assertThrows(IllegalArgumentException.class,()->postgres("127.0.0.1","prod","sslmode=disable"));
        for(String q:new String[]{"","sslmode=disable","sslmode=verify-full&sslmode=disable",
                "sslmode=verify-full&user=postgres","sslmode=verify-full&ssl%6dode=disable",
                "sslmode=verify-full&options=-c%20role%3Dother","sslmode=verify-full#hidden"})
            assertThrows(IllegalArgumentException.class,()->postgres("pg.internal","test",q));
    }

    @Test void databaseScopeAndOriginalRestore() {
        assertThrows(IllegalArgumentException.class,()->new DatabaseDialect(
                "jdbc:postgresql://127.0.0.1:5432/ms_exercise_wallet?sslmode=disable","exercise","trade"));
        assertFalse(new DatabaseDialect(
                "jdbc:mysql://127.0.0.1:23306/ms_exercise_after_trade","exercise","trade").postgres());
    }
}
