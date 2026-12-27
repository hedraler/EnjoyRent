package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.DatabaseDialect;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.mapper.CooperationMapper;
import com.enjoyrent.promotion.service.CooperationService;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PostgresOffersIT {
    @Test
    @EnabledIfEnvironmentVariable(named="ER_ASSISTANT_EPHEMERAL", matches="[0-9a-f]{40}")
    void singleStatementMatchesLegacyQuoteFeesExpiryVisibilityAndTotals() throws Exception {
        assertEquals("exercise",System.getenv("ER_PG_INTEGRATION"));
        assertEquals("25532",System.getenv("MS_PG_PORT"));
        String url="jdbc:postgresql://127.0.0.1:25532/ms_exercise_promotion?sslmode=disable&stringtype=unspecified";
        try(var ds=new SingleConnectionDataSource(url,"ms_exercise_promotion",System.getenv("ER_PG_PROMOTION_PASSWORD"),true)){
            var jdbc=new JdbcTemplate(ds);
            jdbc.execute("SET search_path TO workspace_fixture");
            assertEquals("workspace_fixture",jdbc.queryForObject("SELECT current_schema()",String.class));
            var config=new Configuration();
            config.setDatabaseId("postgresql");
            config.setMapUnderscoreToCamelCase(true);
            config.addMapper(CooperationMapper.class);
            var factory=new SqlSessionFactoryBean();
            factory.setConfiguration(config);
            factory.setDataSource(ds);
            var mapper=new SqlSessionTemplate(factory.getObject()).getMapper(CooperationMapper.class);
            var quotations=new CooperationService(null,mapper,null,null);
            var store=new BusinessStore(jdbc,new DatabaseDialect(url,"exercise","promotion"));
            var service=new OwnerOffers(store,new ObjectMapper(),quotations,new DataSourceTransactionManager(ds));
            var actor=new BusinessActor(10,Set.of("ROLE_OWNER"));
            var expected=service.pendingFor(actor);
            assertEquals(2,expected.total());
            assertEquals(3,expected.first().quote().id());
            assertEquals(8,expected.first().quote().arrivalFeeFen());
            assertEquals(60,expected.first().quote().dealFeeFen());
            ReflectionTestUtils.setField(service,"summaries",true);
            assertEquals(expected,service.pendingFor(actor));
            var mismatch=service.pendingFor(new BusinessActor(12,Set.of("ROLE_OWNER")));
            assertNull(mismatch.first());
            assertEquals(0,mismatch.total());
            assertThrows(ResponseStatusException.class,()->service.pendingFor(new BusinessActor(10,Set.of("ROLE_TENANT"))));
        }
    }
}
