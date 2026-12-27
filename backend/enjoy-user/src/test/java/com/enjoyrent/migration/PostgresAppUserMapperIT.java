package com.enjoyrent.migration;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enjoyrent.identity.mapper.AppUserMapper;
import com.enjoyrent.identity.model.AppUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
class PostgresAppUserMapperIT {
    @Test void mapperAndJdbcShareOnePostgresTransaction() throws Exception {
        int port=Integer.parseInt(System.getenv("MS_PG_PORT"));
        var ds=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+port+
                "/ms_exercise_user?sslmode=disable&stringtype=unspecified","ms_exercise_user",
                System.getenv("ER_PG_USER_PASSWORD"));
        var config=new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setDatabaseId("postgresql");
        config.addMapper(AppUserMapper.class);
        var bean=new MybatisSqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(config);
        var factory=java.util.Objects.requireNonNull(bean.getObject());
        var mapper=new SqlSessionTemplate(factory).getMapper(AppUserMapper.class);
        var db=new JdbcTemplate(ds);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        String suffix=java.util.UUID.randomUUID().toString().substring(0,12);
        var user=account("User_"+suffix);
        var another=account("BatchA_"+suffix);
        var third=account("BatchB_"+suffix);
        tx.executeWithoutResult(status -> {
            assertEquals(1,mapper.insert(user));
            assertNotNull(user.getId());
            assertEquals(1,db.update("INSERT INTO user_role(user_id,role) VALUES(?,'TENANT')",user.getId()));
            var read=mapper.selectOne(new LambdaQueryWrapper<AppUser>().eq(AppUser::getUsername,"user_"+suffix));
            assertEquals(user.getId(),read.getId());
            assertTrue(read.getEnabled());
            assertNotNull(read.getCreatedAt());
            mapper.insert(java.util.List.of(another,third),2);
            assertNotNull(another.getId());
            assertNotEquals(another.getId(),third.getId());
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM app_user WHERE id IN (?,?)",
                    Integer.class,another.getId(),third.getId()));
            assertThrows(org.springframework.dao.DuplicateKeyException.class,()->
                    db.update("INSERT INTO app_user(username,password_hash) VALUES(?,'demo')","USER_"+suffix));
            status.setRollbackOnly();
        });
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM app_user WHERE id IN (?,?,?)",
                Integer.class,user.getId(),another.getId(),third.getId()));
        assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=?",Integer.class,user.getId()));
    }
    private AppUser account(String name) {
        var user=new AppUser();
        user.setUsername(name);
        user.setEnabled(true);
        user.setPasswordHash("test-only");
        return user;
    }
}
