package com.enjoyrent.promotion.service;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.Listings;
import com.enjoyrent.promotion.mapper.CommunityPostMapper;
import com.enjoyrent.promotion.mapper.CooperationMapper;
import com.enjoyrent.promotion.mapper.PromotionContextMapper;
import com.enjoyrent.promotion.mapper.PromotionSourceMapper;
import com.enjoyrent.transport.InternalClient;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 验证 PostgreSQL 中并发重投同一次推广点击时的行锁、去重、回执和来源顺序。
 * 使用独立演练库、受限测试角色和本轮随机标记，只有跨服务的可见性查询由测试控制。
 */
@EnabledIfEnvironmentVariable(named = "ER_PG_INTEGRATION", matches = "exercise")
@EnabledIfEnvironmentVariable(named = "ER_UX_PROMOTION_PASSWORD", matches = "[0-9a-f]{48}")
@EnabledIfEnvironmentVariable(named = "ER_UX_PROMOTION_RUN", matches = "[0-9a-f]{32}")
class PostgresPromotionClickIT {

    /** 只读验证演练库身份和测试触达记录，避免将测试数据写入已有环境。 */
    interface InspectionMapper {

        /** 只允许当前验收脚本创建的专用库与受限账号。 */
        @Select("""
                SELECT current_database() = 'ms_exercise_promotion'
                   AND current_user = 'ms_exercise_promotion_ux'
                   AND current_setting('enjoy.ux_run', true) = #{marker}
                """)
        Boolean isolated(@Param("marker") String marker);

        /** 读取同一租客的触达顺序，验证重放没有插入新的触达。 */
        @Select("SELECT post_id FROM promotion_touch WHERE tenant_user_id=#{tenant} ORDER BY id")
        List<Long> visits(@Param("tenant") long tenant);
    }

    /** 复用实际的 MyBatis 映射，每个事务取得独立连接和会话缓存。 */
    private SqlSessionTemplate mappers(DriverManagerDataSource source) throws Exception {
        var config = new Configuration();
        config.setDatabaseId("postgresql");
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(PromotionSourceMapper.class);
        config.addMapper(CommunityPostMapper.class);
        config.addMapper(CooperationMapper.class);
        config.addMapper(PromotionContextMapper.class);
        config.addMapper(InspectionMapper.class);
        var factory = new SqlSessionFactoryBean();
        factory.setConfiguration(config);
        factory.setDataSource(source);
        return new SqlSessionTemplate(factory.getObject());
    }

    /** 将两个事务阻塞在首次判重之后，随后竞争同一房源锁，确认重试、账号隔离和最近来源。 */
    @Test
    void twoTransactionsShareOneClickAndKeepNewerAttribution() throws Exception {
        int port = Integer.parseInt(System.getenv("MS_PG_PORT"));
        assertTrue(port > 1024 && port <= 65535 && port != 5432 && port != 25432);
        String url = "jdbc:postgresql://127.0.0.1:" + port + "/ms_exercise_promotion"
                + "?sslmode=disable&connectTimeout=5&socketTimeout=25&stringtype=unspecified";
        var source = new DriverManagerDataSource(
                url, "ms_exercise_promotion_ux", System.getenv("ER_UX_PROMOTION_PASSWORD"));
        var session = mappers(source);
        var inspection = session.getMapper(InspectionMapper.class);
        assertEquals(Boolean.TRUE, inspection.isolated(System.getenv("ER_UX_PROMOTION_RUN")));
        assertEquals(List.of(), inspection.visits(12));
        assertEquals(List.of(), inspection.visits(13));

        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(30);
        var listings = mock(Listings.class);
        var barrier = new CyclicBarrier(2);
        var checks = new AtomicInteger();
        when(listings.validPosts(List.of(1L))).thenAnswer(call -> {
            if (checks.incrementAndGet() <= 2) {
                barrier.await(10, TimeUnit.SECONDS);
            }
            return Set.of(1L);
        });
        when(listings.validPosts(List.of(2L))).thenReturn(Set.of(2L));
        var json = new ObjectMapper();
        var events = mock(PromotionEventService.class);
        var context = new PromotionContextService(session.getMapper(PromotionContextMapper.class), listings, json);
        var agreements = new CooperationService(listings, session.getMapper(CooperationMapper.class), context, events);
        var mapper = session.getMapper(CommunityPostMapper.class);
        var posts = new CommunityPostService(mapper, agreements, context, events, mock(InternalClient.class), listings, json);
        var service = new PromotionSourceService(
                session.getMapper(PromotionSourceMapper.class), mapper, posts, agreements, context);
        var actor = new BusinessActor(12, Set.of("ROLE_TENANT"));
        var other = new BusinessActor(13, Set.of("ROLE_TENANT"));
        var click = UUID.randomUUID();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> tx.execute(status -> service.touch(1, actor, click)));
            var retry = pool.submit(() -> tx.execute(status -> service.touch(1, actor, click)));
            assertEquals(Boolean.TRUE, first.get(35, TimeUnit.SECONDS));
            assertEquals(Boolean.TRUE, retry.get(35, TimeUnit.SECONDS));
        }
        assertEquals(2, checks.get());
        assertEquals(List.of(1L), inspection.visits(12));
        assertEquals(Boolean.TRUE, tx.execute(status -> service.touch(1, other, click)));
        assertEquals(Boolean.TRUE, tx.execute(status -> service.touch(2, actor, UUID.randomUUID())));
        assertEquals(Boolean.TRUE, tx.execute(status -> service.touch(1, actor, click)));
        var conflict = assertThrows(ResponseStatusException.class,
                () -> tx.execute(status -> service.touch(2, actor, click)));
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals(List.of(1L, 2L), inspection.visits(12));
        assertEquals(List.of(1L), inspection.visits(13));
        tx.executeWithoutResult(status -> {
            context.lockUnit(1);
            assertEquals(2L, service.source(1, 12).postId());
            assertEquals(1L, service.source(1, 13).postId());
        });
        verifyNoInteractions(events);
    }
}
