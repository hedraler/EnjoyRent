package com.enjoyrent.migration;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.catalog.mapper.PropertyMapper;
import com.enjoyrent.catalog.model.RentalProperty;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
class PostgresPropertyMapperIT {
    @Test void mapperAndJdbcShareOnePostgresTransaction() throws Exception {
        int port=Integer.parseInt(System.getenv("MS_PG_PORT"));
        var ds=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+port+
                "/ms_exercise_property?sslmode=disable&stringtype=unspecified","ms_exercise_property",
                System.getenv("ER_PG_PROPERTY_PASSWORD"));
        var config=new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId("postgresql");
        config.addMapper(PropertyMapper.class);
        var bean=new MybatisSqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(config);
        var factory=java.util.Objects.requireNonNull(bean.getObject());
        var mapper=new SqlSessionTemplate(factory).getMapper(PropertyMapper.class);
        var db=new JdbcTemplate(ds);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        var home=new RentalProperty();
        home.setOwnerUserId(81L);
        home.setVerifiedOwnerId(78L);
        home.setRentalMode("WHOLE");
        home.setAddressKey("0".repeat(64));
        home.setPublished(false);
        tx.executeWithoutResult(status->{
            assertEquals("rental_property",mapper.lockIdAllocation());
            assertEquals(1,mapper.insert(home));
            assertNotNull(home.getId());
            var locked=mapper.lock(home.getId());
            assertFalse(locked.getPublished());
            assertEquals(0L,locked.getVersion());
            assertNotNull(locked.getUpdatedAt());
            var view=mapper.currentPublication(home.getId());
            assertFalse(view.visible());
            assertNull(view.snapshotJson());
            assertEquals(1,db.update("UPDATE rental_property SET version=2 WHERE id=?",home.getId()));
            assertEquals(2,mapper.currentVersion(home.getId()));
            status.setRollbackOnly();
        });
        assertNull(mapper.currentVersion(home.getId()));
    }
}
