package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.DatabaseDialect;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Compares the original six queries with the single-statement snapshot on the same fixed PostgreSQL fixture. */
@EnabledIfEnvironmentVariable(named="ER_ASSISTANT_EPHEMERAL", matches="[0-9a-f]{40}")
class PostgresWorkspaceIT {
    @Test void calendarEmptyPageMissingSummaryMixedProjectionsAndBills() {
        assertEquals("exercise", System.getenv("ER_PG_INTEGRATION"));
        String url = "jdbc:postgresql://127.0.0.1:" + Integer.parseInt(System.getenv("MS_PG_PORT"))
                + "/ms_exercise_trade?sslmode=disable&stringtype=unspecified";
        var ds = new SingleConnectionDataSource(url,"ms_exercise_trade",System.getenv("ER_PG_TRADE_PASSWORD"),true);
        try {
            var sql = new JdbcTemplate(ds);
            assertEquals(1,sql.queryForObject("SELECT COUNT(*) FROM rentagent_isolated_probe WHERE token=?",
                    Integer.class,System.getenv("ER_ASSISTANT_EPHEMERAL")));
            sql.execute("SET search_path TO workspace_fixture");
            assertEquals("workspace_fixture",sql.queryForObject("SELECT current_schema()",String.class));
            var store = new BusinessStore(sql,new DatabaseDialect(url,"exercise","trade"));
            var service = new OwnerWorkspaceService(store,new ObjectMapper(),null,null);
            var day = Instant.parse("2030-04-01T16:00:00Z");
            var now = day.plusSeconds(3600);
            for (var owner : List.of(11,12,13,14)) {
                for (int shift : List.of(0,1)) {
                    var start=day.plus(shift,ChronoUnit.DAYS);
                    var from=Timestamp.from(start);
                    var to=Timestamp.from(start.plus(1,ChronoUnit.DAYS));
                    for (int page : List.of(1,2,9999)) {
                        assertEquals(service.localOverview(owner,from,to,now,page,2,true),
                                service.snapshot(owner,from,to,now,page,2));
                    }
                }
            }
            var start=Timestamp.from(day);
            var end=Timestamp.from(day.plus(1,ChronoUnit.DAYS));
            var local=service.snapshot(11,start,end,now,1,50);
            assertEquals(List.of(3L,1L,2L),local.schedule().items().stream()
                    .map(OwnerWorkspaceService.Visit::id).toList());
            assertEquals(3,local.schedule().total());
            assertEquals(1,local.next().id());
            assertEquals(1357,local.next().arrivalFen());
            assertEquals(0,local.schedule().items().getLast().arrivalFen());
            assertEquals("visitor",local.next().tenant());
            assertEquals(2,local.requests().total());
            assertEquals(5,local.requests().items().getFirst().id());
            assertEquals(new OwnerWorkspaceService.Bills(5,5000001234L),local.bills());
            var noVisits=service.snapshot(13,start,end,now,1,50);
            assertTrue(noVisits.schedule().items().isEmpty());
            assertNull(noVisits.next());
            assertEquals(new OwnerWorkspaceService.Bills(1,92),noVisits.bills());
            var empty=service.snapshot(14,start,end,now,1,50);
            assertEquals(new OwnerWorkspaceService.Bills(0,0),empty.bills());
        } finally {
            ds.destroy();
        }
    }
}
