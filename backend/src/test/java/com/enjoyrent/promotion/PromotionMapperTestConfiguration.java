package com.enjoyrent.promotion;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.promotion.mapper.CreatorMapper;

import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import javax.sql.DataSource;

/** 推广数据库测试的映射与审计配置，使用测试上下文已有的独立数据源。 */
@TestConfiguration(proxyBeanMethods = false)
@org.springframework.context.annotation.Import(com.enjoyrent.promotion.service.PromotionAuditWriter.class)
@MapperScan(basePackageClasses = CreatorMapper.class, sqlSessionFactoryRef = "promotionFactory")
public class PromotionMapperTestConfiguration {

    /** 按正式默认行为启用驼峰映射，供推广Mapper与现有事务管理器共用测试连接。 */
    @Bean
    public SqlSessionFactory promotionFactory(DataSource source) throws Exception {
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(source);
        var configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(configuration);
        return factory.getObject();
    }
}
