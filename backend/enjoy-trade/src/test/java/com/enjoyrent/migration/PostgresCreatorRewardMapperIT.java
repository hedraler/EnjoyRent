package com.enjoyrent.migration;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.booking.creator.CreatorRewardMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
class PostgresCreatorRewardMapperIT {
    @Test void mapperAndJdbcShareOnePostgresTransaction() throws Exception {
        int port=Integer.parseInt(System.getenv("MS_PG_PORT"));
        var ds=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+port+
                "/ms_exercise_trade?sslmode=disable&stringtype=unspecified","ms_exercise_trade",
                System.getenv("ER_PG_TRADE_PASSWORD"));
        var config=new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId("postgresql");
        config.addMapper(CreatorRewardMapper.class);
        var bean=new MybatisSqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(config);
        var factory=java.util.Objects.requireNonNull(bean.getObject());
        var mapper=new SqlSessionTemplate(factory).getMapper(CreatorRewardMapper.class);
        var db=new JdbcTemplate(ds);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        tx.executeWithoutResult(status->{
            assertTrue(mapper.rewardCounts(73L,"all","公寓").isEmpty());
            assertTrue(mapper.rewards(73L,"all","all","房源",10,0).isEmpty());
            assertNull(mapper.reward(73L,7L));
            assertNotNull(mapper.rewardSummary(73L));
            assertEquals(1,db.queryForObject("SELECT 1",Integer.class));
            status.setRollbackOnly();
        });
    }
}
