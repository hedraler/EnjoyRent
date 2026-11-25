package com.enjoyrent.wallet;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.mapper.*;
import com.enjoyrent.wallet.service.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.core.env.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 推广资金的真实MySQL集成测试，验证原子记账、并发幂等、预留释放和不可变分录。使用可清理的随机独立测试库及正式SQL，不启动Spring Boot或HTTP服务器，不往业务库写入测试流水。 */
@SpringJUnitConfig(WalletPersistenceIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class WalletPersistenceIT {
    @Autowired WalletDemoService demo;
    @Autowired WalletLedgerService ledger;
    @Autowired WalletQueryService query;
    @Autowired WalletAccountMapper accounts;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DataSource source;
    private JdbcTemplate jdbc;
    private BusinessActor owner,other,admin;

    /** 每个用例创建不同的虚构账号，避免业务标识和余额在用例间混用。 */
    @BeforeEach
    void setup(){jdbc=new JdbcTemplate(source);owner=user("OWNER");other=user("OWNER");admin=user("ADMIN");}

    /** 新用户只读查询返回零余额，不因GET式查询开户或产生流水。 */
    @Test
    void readsDoNotCreateAccountOrLedger(){
        assertThat(query.summary(owner).accountId()).isNull();assertThat(query.summary(owner).availableFen()).isZero();
        assertThat(query.transactions(owner,1,10).items()).isEmpty();assertThat(query.reservations(owner,1,10).items()).isEmpty();
        assertThat(accounts.findUser(owner.userId())).isNull();assertThat(query.reconcile(owner.userId(),admin).consistent()).isTrue();
    }

    /** 模拟充值金额由服务端套餐决定，同UUID幂等返回原流水及原操作后余额。 */
    @Test
    void topUpIsBalancedAndIdempotent(){
        UUID id=UUID.randomUUID();Transaction first=demo.topUp(new TopUp("SMALL",id),owner);
        demo.topUp(new TopUp("MEDIUM",UUID.randomUUID()),owner);
        Transaction repeated=demo.topUp(new TopUp("SMALL",id),owner);
        assertThat(repeated).isEqualTo(first);assertThat(first.amountFen()).isEqualTo(10000);assertThat(first.entries()).hasSize(1);
        assertThat(query.summary(owner).availableFen()).isEqualTo(60000);assertThat(query.transactions(owner,1,10).total()).isEqualTo(2);
        assertThat(query.reconcile(owner.userId(),admin).consistent()).isTrue();
        status(409,()->demo.topUp(new TopUp("LARGE",id),owner));
    }

    /** 并发提交相同充值UUID仅入账一次，其他请求得到同一个稳定流水ID。 */
    @Test
    void concurrentTopUpHasOnePosting() throws Exception {
        UUID id=UUID.randomUUID();CountDownLatch start=new CountDownLatch(1);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)){
            Callable<Transaction> work=()->{start.await();return demo.topUp(new TopUp("SMALL",id),owner);};
            Future<Transaction> first=pool.submit(work),second=pool.submit(work);start.countDown();
            Transaction one=first.get(10,TimeUnit.SECONDS),two=second.get(10,TimeUnit.SECONDS);
            assertThat(one).isEqualTo(two);
        }
        assertThat(query.summary(owner).availableFen()).isEqualTo(10000);assertThat(query.transactions(owner,1,10).total()).isEqualTo(1);
    }

    /** 调用方旧的可重复读快照不能使并发已完成的幂等流水或其分录消失。 */
    @Test
    void idempotentResponseUsesCurrentReadInsideOlderOuterSnapshot(){
        UUID id=UUID.randomUUID();TransactionTemplate outer=transaction();outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        outer.execute(state->{
            assertThat(accounts.findUser(owner.userId())).isNull();
            try(ExecutorService pool=Executors.newSingleThreadExecutor()){
                Transaction committed=pool.submit(()->demo.topUp(new TopUp("SMALL",id),owner)).get(10,TimeUnit.SECONDS);
                Transaction repeated=demo.topUp(new TopUp("SMALL",id),owner);
                assertThat(repeated).isEqualTo(committed);assertThat(repeated.entries()).hasSize(1);
            }catch(Exception exception){throw new IllegalStateException(exception);}
            return null;
        });
        assertThat(query.transactions(owner,1,10).total()).isEqualTo(1);
    }

    /** 调用方事务回滚时，对手账户、用户投影和分录一起回滚。 */
    @Test
    void postingRollsBackWithCallingTransaction(){
        transaction().execute(state->{demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);state.setRollbackOnly();return null;});
        assertThat(query.summary(owner).availableFen()).isZero();assertThat(query.transactions(owner,1,10).total()).isZero();
        assertThat(query.reconcile(owner.userId(),admin).consistent()).isTrue();
    }

    /** 到场和成交用途各自预留，相同业务不重复冻结，释放只使用服务端预留金额并保持幂等。 */
    @Test
    void independentRewardReservationsAndReleaseAreBalanced(){
        demo.topUp(new TopUp("LARGE",UUID.randomUUID()),owner);demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);
        Reservation arrival=reserve(owner, Purpose.ARRIVAL_REWARD,"booking_1",2000);
        Reservation deal=reserve(owner,Purpose.DEAL_REWARD,"intention_1",100000);
        assertThat(reserve(owner,Purpose.ARRIVAL_REWARD,"booking_1",2000).id()).isEqualTo(arrival.id());
        assertThat(query.summary(owner).availableFen()).isEqualTo(8000);assertThat(query.summary(owner).frozenFen()).isEqualTo(102000);
        status(409,()->reserve(owner,Purpose.ARRIVAL_REWARD,"booking_1",3000));
        Reservation released=transaction().execute(state->ledger.release(owner.userId(),deal.id(),"意向取消"));
        assertThat(released.status()).isEqualTo("RELEASED");
        Reservation repeated=transaction().execute(state->ledger.release(owner.userId(),deal.id(),"重复通知"));
        assertThat(repeated).isEqualTo(released);
        assertThat(query.summary(owner).availableFen()).isEqualTo(108000);assertThat(query.summary(owner).frozenFen()).isEqualTo(2000);
        status(409,()->reserve(owner,Purpose.DEAL_REWARD,"intention_1",100000));
        assertThat(query.reconcile(owner.userId(),admin).consistent()).isTrue();
    }

    /** 余额不足时没有部分冻结或空流水，两个并发不同业务不能超额花费同一余额。 */
    @Test
    void insufficientFundsAndConcurrentReservationsCannotOverspend() throws Exception {
        demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);
        status(409,()->reserve(owner,Purpose.DEAL_REWARD,"too_large",20000));
        CountDownLatch start=new CountDownLatch(1);
        try(ExecutorService pool=Executors.newFixedThreadPool(2)){
            Callable<Integer> first=()->attemptReserve(start,"one"),second=()->attemptReserve(start,"two");
            Future<Integer> one=pool.submit(first),two=pool.submit(second);start.countDown();
            assertThat(List.of(one.get(10,TimeUnit.SECONDS),two.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(query.summary(owner).availableFen()).isEqualTo(2000);assertThat(query.summary(owner).frozenFen()).isEqualTo(8000);
        assertThat(query.transactions(owner,1,10).total()).isEqualTo(2);assertThat(query.reservations(owner,1,10).total()).isEqualTo(1);
        assertThat(query.reconcile(owner.userId(),admin).consistent()).isTrue();
    }

    /** 预留随业务状态回滚，调用方不能绕过事务边界独立冻结资金。 */
    @Test
    void reservationsRequireAndJoinBusinessTransaction(){
        demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);
        assertThatThrownBy(()->ledger.reserve(owner.userId(),Purpose.ARRIVAL_REWARD,"no_tx",1000))
                .isInstanceOf(IllegalTransactionStateException.class);
        transaction().execute(state->{ledger.reserve(owner.userId(),Purpose.ARRIVAL_REWARD,"rollback",1000);state.setRollbackOnly();return null;});
        assertThat(query.summary(owner).frozenFen()).isZero();assertThat(query.transactions(owner,1,10).total()).isEqualTo(1);
        assertThat(query.reservations(owner,1,10).total()).isZero();
    }

    /** 普通查询只读本人，内部释放也不能把他人预留ID用于自己的账户。 */
    @Test
    void ownershipAndAuditRolesAreEnforced(){
        demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);demo.topUp(new TopUp("SMALL",UUID.randomUUID()),other);
        Reservation held=reserve(owner,Purpose.ARRIVAL_REWARD,"owner_only",1000);
        status(404,()->transaction().execute(state->ledger.release(other.userId(),held.id(),"非法释放")));
        assertThat(query.transactions(other,1,10).items()).hasSize(1);assertThat(query.reservations(other,1,10).items()).isEmpty();
        status(403,()->query.reconcile(owner.userId(),owner));
        status(403,()->demo.topUp(new TopUp("SMALL",UUID.randomUUID()),new BusinessActor(other.userId(),Set.of("ROLE_TENANT"))));
    }

    /** 数据库拒绝普通SQL改写或删除已提交的业务流水和分录。 */
    @Test
    void databaseRejectsLedgerUpdateAndDelete(){
        Transaction posted=demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);
        for(String sql:List.of("UPDATE wallet_transaction SET note='tampered' WHERE id=?","DELETE FROM wallet_transaction WHERE id=?",
                "UPDATE wallet_entry SET delta_fen=1 WHERE transaction_id=?","DELETE FROM wallet_entry WHERE transaction_id=?")){
            assertThatThrownBy(()->jdbc.update(sql,posted.id())).isInstanceOfSatisfying(DataAccessException.class,
                    exception->{assertThat(exception.getMostSpecificCause()).isInstanceOf(java.sql.SQLException.class);
                        assertThat(((java.sql.SQLException)exception.getMostSpecificCause()).getSQLState()).isEqualTo("45000");});
        }
        assertThat(query.reconcile(owner.userId(),admin).consistent()).isTrue();
    }

    /** 人为破坏测试投影时核对能发现差异，不会自行覆盖余额；用例结束回滚该破坏。 */
    @Test
    void reconciliationDetectsProjectionMismatchWithoutRepair(){
        demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);
        transaction().execute(state->{
            jdbc.update("UPDATE wallet_account SET available_fen=available_fen+1 WHERE owner_user_id=?",owner.userId());
            Reconciliation report=query.reconcile(owner.userId(),admin);assertThat(report.consistent()).isFalse();
            assertThat(report.mismatchedAccounts()).isPositive();assertThat(report.globalAccountNetFen()).isEqualTo(1);
            assertThat(query.summary(owner).availableFen()).isEqualTo(10001);state.setRollbackOnly();return null;
        });
        assertThat(query.reconcile(owner.userId(),admin).consistent()).isTrue();
    }

    /** 账户上限与非法业务金额被拒绝，整数边界不能造成负余额。 */
    @Test
    void rejectsInvalidAmountsAndBalanceOverflow(){
        demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);
        status(400,()->reserve(owner,Purpose.ARRIVAL_REWARD,"zero",0));
        status(400,()->reserve(owner,Purpose.ARRIVAL_REWARD,"bad key",10));
        transaction().execute(state->{
            jdbc.update("UPDATE wallet_account SET available_fen=? WHERE owner_user_id=?",WalletLedgerService.MAX_BALANCE_FEN,owner.userId());
            status(409,()->demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner));state.setRollbackOnly();return null;
        });
        assertThat(query.summary(owner).availableFen()).isEqualTo(10000);
    }

    /** 通过真正的业务事务调用预留核心。 */
    private Reservation reserve(BusinessActor actor,Purpose purpose,String key,long amount){return transaction().execute(state->ledger.reserve(actor.userId(),purpose,key,amount));}

    /** 等待并发起一次相同余额上的预留，返回明确成功或业务冲突状态。 */
    private int attemptReserve(CountDownLatch start,String key) throws InterruptedException {
        start.await();try{reserve(owner,Purpose.ARRIVAL_REWARD,key,8000);return 200;}catch(ResponseStatusException exception){return exception.getStatusCode().value();}
    }

    /** 创建使用实际数据库事务管理器的业务边界。 */
    private TransactionTemplate transaction(){return new TransactionTemplate(transactions);}

    /** 在独立测试库中创建虚构账号和对应角色。 */
    private BusinessActor user(String role){
        String name="wallet_"+UUID.randomUUID().toString().replace("-","").substring(0,16);
        jdbc.update("INSERT INTO app_user(username,password_hash,enabled) VALUES(?,'test-only',TRUE)",name);
        long id=jdbc.queryForObject("SELECT id FROM app_user WHERE username=?",Long.class,name);jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,?)",id,role);
        return new BusinessActor(id,Set.of("ROLE_"+role));
    }

    /** 校验失败必须具有预期业务状态，不能把数据库故障当作正常拒绝。 */
    private void status(int expected,org.assertj.core.api.ThrowableAssert.ThrowingCallable work){assertThatThrownBy(work).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(expected));}

    /** 资金测试的最小Spring配置，注册独立库、真实Mapper和事务服务，不扫描Web或启动服务器。 */
    @org.springframework.boot.test.context.TestConfiguration @EnableTransactionManagement
    @Import({WalletLedgerService.class,WalletDemoService.class,WalletQueryService.class})
    static class Config {
        /** 创建并在上下文结束时销毁严格隔离的随机测试库。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception{return new WalletTestDatabase();}
        /** 连接池由测试数据库容器对象统一关闭。 */
        @Bean(destroyMethod="") DataSource source(WalletTestDatabase database){return database.source();}
        /** 创建真实MyBatis映射，启用下划线字段到Java属性转换。 */
        @Bean SqlSessionFactory factory(DataSource source) throws Exception {
            var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(source);var config=new MybatisConfiguration();config.setMapUnderscoreToCamelCase(true);
            for(Class<?> mapper:List.of(WalletAccountMapper.class,WalletLedgerMapper.class,WalletReservationMapper.class))config.addMapper(mapper);
            factory.setConfiguration(config);return factory.getObject();
        }
        /** 注册账户映射代理。 */
        @Bean WalletAccountMapper accounts(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(WalletAccountMapper.class);}
        /** 注册不可变流水映射代理。 */
        @Bean WalletLedgerMapper ledger(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(WalletLedgerMapper.class);}
        /** 注册预留映射代理。 */
        @Bean WalletReservationMapper reservations(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(WalletReservationMapper.class);}
        /** 注册本次独立测试库的事务管理器。 */
        @Bean PlatformTransactionManager transactions(DataSource source){return new DataSourceTransactionManager(source);}
        /** 测试显式模拟demo环境，正式应用仍按运行环境决定开关。 */
        @Bean WalletSimulationPolicy policy(){var environment=new org.springframework.mock.env.MockEnvironment();environment.setActiveProfiles("demo");return new WalletSimulationPolicy(environment);}
    }
}
