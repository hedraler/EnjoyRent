package com.enjoyrent.migration;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.common.business.*;
import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Funds.*;
import com.enjoyrent.wallet.controller.WalletCommands;
import com.enjoyrent.wallet.mapper.*;
import com.enjoyrent.wallet.service.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@EnabledIfEnvironmentVariable(named="ER_PG_INTEGRATION",matches="exercise")
class PostgresWalletLedgerIT {
    @Test void originalReceiptReservationsSettlementAndReversalAreBalanced() throws Exception {
        int port=Integer.parseInt(System.getenv("MS_PG_PORT"));
        String url="jdbc:postgresql://127.0.0.1:"+port+"/ms_exercise_wallet?sslmode=disable&stringtype=unspecified";
        var ds=new DriverManagerDataSource(url,"ms_exercise_wallet",System.getenv("ER_PG_WALLET_PASSWORD"));
        var tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        var jdbc=new JdbcTemplate(ds);
        var config=new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.setLocalCacheScope(org.apache.ibatis.session.LocalCacheScope.STATEMENT);
        config.setDatabaseId("postgresql");
        config.addMapper(WalletAccountMapper.class);
        config.addMapper(WalletLedgerMapper.class);
        config.addMapper(WalletReservationMapper.class);
        var factory=new MybatisSqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setConfiguration(config);
        var session=new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var accounts=session.getMapper(WalletAccountMapper.class);
        var ledger=session.getMapper(WalletLedgerMapper.class);
        var reservations=session.getMapper(WalletReservationMapper.class);
        var dialect=new DatabaseDialect(url,"exercise","wallet");
        var db=new BusinessStore(jdbc,dialect);
        var outbox=new DomainOutbox(event->{},jdbc,dialect,new ObjectMapper());
        var service=new WalletLedgerService(accounts,outbox,ledger,reservations);
        var api=new WalletCommands(db,tx,mock(MemberStatus.class),service);
        long owner=88000000001L,creator=88000000002L;
        var request=UUID.randomUUID();
        Delegation.start(new Trust.Verified("trade",Trust.Identity.visitor(),request.toString(),"test","local"));
        try {
            tx.executeWithoutResult(status->{
                status.setRollbackOnly();
                assertFalse(jdbc.queryForObject("SELECT has_table_privilege('wallet_entry','UPDATE,DELETE')",Boolean.class));
                jdbc.update("INSERT INTO wallet_member VALUES(?,true,1),(?,true,1)",owner,creator);
                var first=service.simulatedTopUp(owner,"SMALL",120000,request);
                assertEquals(first,service.simulatedTopUp(owner,"SMALL",120000,request));
                assertThrows(ResponseStatusException.class,()->service.simulatedTopUp(owner,"SMALL",130000,request));
                assertEquals(1,first.entries().size());
                assertEquals(120000,first.availableAfter());
                assertEquals(0,first.frozenAfter());
                var undo=Command.reserve("TEST_CANCEL",owner,"DEAL_REWARD",7000);
                assertEquals("CANCELLED",api.cancel(undo).state());
                assertEquals("CANCELLED",api.execute(undo).state());
                var reserve=Command.reserve("TEST_RESERVE",owner,"ARRIVAL_REWARD",20000);
                var held=api.execute(reserve);
                assertEquals(held,api.status(reserve));
                assertEquals(held,api.execute(reserve));
                assertEquals(20000,accounts.findUser(owner).getFrozenFen());
                assertThrows(ResponseStatusException.class,()->api.status(
                        Command.reserve("TEST_RESERVE",owner,"ARRIVAL_REWARD",20001)));
                var release=Command.release(owner,held.reservation());
                var released=api.execute(release);
                assertEquals("DONE",released.state());
                assertEquals(released,api.execute(release));
                assertEquals(0,accounts.findUser(owner).getFrozenFen());
                var second=api.execute(Command.reserve("TEST_TWO",owner,"DEAL_REWARD",10000));
                var settle=new Command("REWARD_88881",Action.SETTLE,owner,creator,second.reservation(),null,10000,60);
                assertEquals(api.execute(settle),api.execute(settle));
                assertEquals(9940,accounts.findUser(creator).getAvailableFen());
                assertEquals(110000,accounts.findUser(owner).getAvailableFen());
                var reverse=new Command("REVERSE_88881",Action.REVERSE,owner,creator,second.reservation(),null,10000,60);
                assertEquals(api.execute(reverse),api.execute(reverse));
                var account=accounts.findUser(owner);
                assertEquals(120000,account.getAvailableFen());
                assertEquals(0,account.getFrozenFen());
                assertEquals(0,accounts.findUser(creator).getAvailableFen());
                assertEquals(0,accounts.globalNet());
                assertEquals(0,ledger.unbalancedTransactions());
                assertEquals(0,ledger.mismatchedAccounts());
                assertEquals(8,ledger.count(account.getId()));
                assertEquals(8,ledger.search(account.getId(),"",20,0).size());
                assertEquals(1,ledger.searchCount(account.getId(),request.toString()));
                assertEquals(8,api.postings(new Display.Page(0,100)).stream().filter(p->p.user()==owner).count());
                outbox.change("WalletPosted","WALLET",first.id(),1,Map.of("id",first.id()));
                assertEquals(1,db.count("SELECT COUNT(*) FROM domain_event_outbox WHERE event_id=?","WalletPosted_"+first.id()+"_1"));
                assertThrows(IllegalStateException.class,()->outbox.change("WalletPosted","WALLET",first.id(),1,Map.of("id",0)));
                assertEquals(1,outbox.next("wallet_test",owner));
                assertEquals(2,outbox.next("wallet_test",owner));
            });
        } finally { Delegation.finish(); }
        assertNull(accounts.findUser(owner));
        assertEquals(0,db.count("SELECT COUNT(*) FROM wallet_transaction WHERE business_key=?",request.toString()));
    }
}
