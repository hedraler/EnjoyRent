package com.enjoyrent.coupon;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static com.enjoyrent.coupon.Coupons.*;
import static org.assertj.core.api.Assertions.*;

/** 使用真实 Redis 和隔离 MySQL 验证争抢、重投、拒绝返还、库存修复和权限。上下文中没有 MQ 或 Outbox。 */
@SpringJUnitConfig(CouponIssuanceIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class CouponIssuanceIT {
    static final String PREFIX="enjoy-rent:coupon-test:"+UUID.randomUUID()+":";
    /** 组装租金券发放测试所需的数据库事务和 Redis 消息流。由用例控制消费与重试时机。 */
    @Configuration @EnableTransactionManagement
    @Import({BusinessStore.class,CouponIssuer.class,CouponCampaigns.class,TenantCoupons.class})
    static class Config {
        /** 根据项目结构创建临时 MySQL 库，随测试上下文一同关闭。 */
        @Bean(destroyMethod="close") WalletTestDatabase isolated() throws Exception {return new WalletTestDatabase("enjoy_rent_schema.sql");}
        /** 为租金券业务和库存断言提供访问同一临时库的 JDBC 模板。 */
        @Bean JdbcTemplate jdbc(WalletTestDatabase db){return new JdbcTemplate(db.source());}
        /** 将活动与发券服务的事务绑定到隔离数据源。 */
        @Bean DataSourceTransactionManager tx(WalletTestDatabase db){return new DataSourceTransactionManager(db.source());}
        /** 按测试主机和端口配置 Lettuce，连接独立的 Redis 测试实例。 */
        @Bean LettuceConnectionFactory factory(){return new LettuceConnectionFactory(System.getProperty("test.redis.host","127.0.0.1"),
                Integer.getInteger("test.redis.port",16379));}
        /** 提供读写租金券库存和消息流的字符串操作模板。 */
        @Bean StringRedisTemplate redis(LettuceConnectionFactory f){return new StringRedisTemplate(f);}
        /** 用本轮随机前缀隔离活动库存、领取标记和待处理的发券请求。 */
        @Bean CouponStream stream(StringRedisTemplate r){return new CouponStream(r,PREFIX);}
        /** 关闭自动轮询，由测试显式触发消费和积压回收。 */
        @Bean CouponWorker worker(CouponStream s,CouponIssuer i,BusinessStore db){return new CouponWorker(s,i,db,false,0,400);}
    }
    @Autowired JdbcTemplate sql;
    @Autowired CouponWorker worker;
    @Autowired CouponIssuer issuer;
    @Autowired CouponStream stream;
    @Autowired CouponCampaigns campaigns;
    @Autowired TenantCoupons tenants;
    @Autowired StringRedisTemplate redis;
    final BusinessActor owner=new BusinessActor(1,Set.of("ROLE_OWNER"));
    final List<Long> opened=new ArrayList<>();
    /** 合成一千个真实启用的租客账户，仅存在于本次随机库。 */
    @BeforeEach void accounts(){
        sql.update("INSERT IGNORE INTO app_user(id,username,password_hash) VALUES(1,'发行人','fixture'),(2,'另一房东','fixture')");
        sql.update("INSERT IGNORE INTO user_role(user_id,role) VALUES(1,'OWNER'),(2,'OWNER')");
        sql.update("""
            INSERT IGNORE INTO app_user(id,username,password_hash)
            WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<1000)
            SELECT 10000+i,CONCAT('coupon_tenant_',i),'fixture' FROM n
            """);
        sql.update("INSERT IGNORE INTO user_role(user_id,role) SELECT id,'TENANT' FROM app_user WHERE id>10000");
    }
    /** 精确删除本次活动的四个 Redis 键。 */
    @AfterEach void cleanup(){for(long id:opened) redis.delete(stream.keys(id));}
    /** 构造已验证身份。 */
    BusinessActor tenant(long i){return new BusinessActor(10000+i,Set.of("ROLE_TENANT"));}
    /** 测试以 Redis 服务端时钟为准，避免休眠虚拟机与应用时钟差异。 */
    Instant redisNow(){
        return Instant.ofEpochSecond(Long.parseLong(redis.execute(new DefaultRedisScript<>("return redis.call('TIME')[1]",String.class),List.of())));
    }
    /** 创建草稿并走完整发布流程。 */
    Campaign open(int total,Instant end){
        var now=redisNow();
        var d=new Draft("首期租金券",300000L,20000L,total,now.minusSeconds(86400),end,end.plusSeconds(86400),null);
        var c=campaigns.save(null,d,owner);opened.add(c.id());return campaigns.publish(c.id(),owner);
    }
    /** 检查 MySQL 剩余库存。 */
    int remaining(long id){return sql.queryForObject("SELECT remaining FROM coupon_campaign WHERE id=?",Integer.class,id);}
    /** 获取本人库内结果。 */
    Result result(long id,Result r,BusinessActor a){return tenants.result(id,UUID.fromString(r.claimId()),a);}
    /** 一千个请求同时放行，领取一百张，重复点击不会再写入 Stream。 */
    @Test void oneThousandTenantsForOneHundredTickets() throws Exception {
        long id=open(100,redisNow().plusSeconds(86400)).id();
        Map<Integer,Result> accepted=new HashMap<>();int soldOut=0;
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var ready=new CountDownLatch(1000);var start=new CountDownLatch(1);var calls=new ArrayList<Future<Result>>();
            for(int i=1;i<=1000;i++){var actor=tenant(i);calls.add(pool.submit(()->{ready.countDown();start.await();return tenants.claim(id,actor);}));}
            assertThat(ready.await(15,TimeUnit.SECONDS)).isTrue();start.countDown();
            for(int i=0;i<calls.size();i++){
                var r=calls.get(i).get(45,TimeUnit.SECONDS);
                if(r.status().equals("PROCESSING")) accepted.put(i+1,r);else {assertThat(r.status()).isEqualTo("SOLD_OUT");soldOut++;}
            }
        }
        assertThat(accepted).hasSize(100);assertThat(soldOut).isEqualTo(900);
        var first=accepted.entrySet().iterator().next();
        for(int i=0;i<4;i++) assertThat(tenants.claim(id,tenant(first.getKey()))).isEqualTo(first.getValue());
        assertThat(redis.opsForStream().size(stream.keys(id).getLast())).isEqualTo(100L);
        assertThat(remaining(id)).isEqualTo(100);
        for(int i=0;i<4;i++) worker.batch(id,0,32);
        assertThat(remaining(id)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(DISTINCT tenant_user_id) FROM user_coupon WHERE campaign_id=?",Integer.class,id)).isEqualTo(100);
        for(var pair:accepted.entrySet()) assertThat(result(id,pair.getValue(),tenant(pair.getKey())).status()).isEqualTo("SUCCESS");
        assertThat(redis.opsForStream().pending(stream.keys(id).getLast(),"issuers").getTotalPendingMessages()).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM booking",Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM domain_event_outbox",Integer.class)).isZero();
        System.out.println("COUPON_RUSH tenants=1000 accepted=100 soldOut=900 distinctIssued=100 pending=0 dbRemaining=0");
    }
    /** 同一租客的并发重试共享受理编号，过期后只出现在本人的过期券与发行方统计中。 */
    @Test void simultaneousClicksAndExpiredWallet() throws Exception {
        long id=open(2,redisNow().plusSeconds(86400)).id();var a=tenant(93);
        var ids=new HashSet<String>();var start=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var replies=new ArrayList<Future<Result>>();
            for(int n=0;n<40;n++) replies.add(pool.submit(()->{start.await();return tenants.claim(id,a);}));
            start.countDown();for(var reply:replies) ids.add(reply.get(10,TimeUnit.SECONDS).claimId());
        }
        assertThat(ids).hasSize(1);worker.batch(id,0,32);assertThat(remaining(id)).isOne();
        var ticket=tenants.result(id,UUID.fromString(ids.iterator().next()),a);
        sql.update("UPDATE user_coupon SET use_until=UTC_TIMESTAMP()-INTERVAL 1 DAY WHERE id=?",ticket.couponId());
        assertThat(tenants.wallet(a,"EXPIRED",1,50).items()).extracting(Ticket::id).contains(ticket.couponId());
        assertThat(tenants.wallet(a,"AVAILABLE",1,50).items()).extracting(Ticket::id).doesNotContain(ticket.couponId());
        assertThat(tenants.wallet(tenant(94),"ALL",1,50).items()).extracting(Ticket::id).doesNotContain(ticket.couponId());
        var c=campaigns.list(owner,1,50).items().stream().filter(x->x.id()==id).findFirst().orElseThrow();
        assertThat(c.expired()).isOne();assertThat(c.claimed()).isOne();assertThat(c.used()).isZero();
    }
    /** 在事务提交和 XACK 之间中断，通过另一消费者接管，结果和原券号均不变。 */
    @Test void reclaimAfterCommitAndStorageLoss(){
        long id=open(3,redisNow().plusSeconds(86400)).id();var a=tenant(1);var b=tenant(2);
        var r=tenants.claim(id,a);var messages=stream.fresh(id,1);assertThat(messages).hasSize(1);
        assertThat(issuer.issue(messages.getFirst()).status()).isEqualTo("SUCCESS");var ticket=result(id,r,a).couponId();
        assertThat(ticket).isNotNull();assertThat(tenants.wallet(a,"AVAILABLE",1,50).items()).extracting(Ticket::id).contains(ticket);
        // 模拟节点在提交后退出，从未执行 XACK。第二个消费者用 XAUTOCLAIM 获取同一条任务。
        var second=new CouponStream(redis,PREFIX);var redelivery=second.reclaim(id,0,1);assertThat(redelivery).containsExactly(messages.getFirst());
        assertThat(issuer.issue(redelivery.getFirst()).couponId()).isEqualTo(ticket);second.ack(id,redelivery.getFirst());
        assertThat(result(id,r,a).couponId()).isEqualTo(ticket);assertThat(remaining(id)).isEqualTo(2);
        var pending=tenants.claim(id,b);redis.delete(stream.keys(id).get(1));
        assertThatThrownBy(()->tenants.claim(id,tenant(3))).isInstanceOf(ResponseStatusException.class);
        campaigns.repair(id,owner);assertThat(redis.opsForValue().get(stream.keys(id).get(1))).isEqualTo("1");
        redis.opsForValue().set(stream.keys(id).get(1),"3");
        assertThatThrownBy(()->tenants.claim(id,tenant(3))).isInstanceOf(ResponseStatusException.class);
        campaigns.repair(id,owner);assertThat(redis.opsForValue().get(stream.keys(id).get(1))).isEqualTo("1");
        redis.delete(stream.keys(id).get(2));assertThatThrownBy(()->tenants.claim(id,tenant(3))).isInstanceOf(ResponseStatusException.class);
        campaigns.repair(id,owner);assertThat(tenants.claim(id,b)).isEqualTo(pending);
        campaigns.stop(id,owner);assertThat(tenants.claim(id,tenant(3)).status()).isEqualTo("ENDED");
        worker.batch(id,0,5);assertThat(result(id,pending,b).status()).isEqualTo("SUCCESS");
        assertThat(remaining(id)).isOne();assertThat(tenants.wallet(b,"AVAILABLE",1,50).items()).extracting(Ticket::campaignId).contains(id);
        redis.delete(stream.keys(id).getLast());
        assertThatThrownBy(()->campaigns.repair(id,owner)).isInstanceOf(ResponseStatusException.class);
        assertThat(remaining(id)).isOne();
    }
    /** 失败提交后返还一次，未知数据库异常时不确认也不返还。 */
    @Test void transientAndDefinitiveFailures(){
        long id=open(1,redisNow().plusSeconds(86400)).id();var a=tenant(15);var r=tenants.claim(id,a);
        var task=stream.fresh(id,1).getFirst();
        sql.execute("CREATE TRIGGER coupon_fail_test BEFORE INSERT ON user_coupon FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated temporary fault'");
        try {worker.batch(id,0,1);assertThat(result(id,r,a).status()).isEqualTo("PROCESSING");assertThat(remaining(id)).isOne();
            assertThat(tenants.claim(id,tenant(16)).status()).isEqualTo("SOLD_OUT");}finally{sql.execute("DROP TRIGGER coupon_fail_test");}
        sql.update("DELETE FROM user_role WHERE user_id=? AND role='TENANT'",a.userId());
        worker.batch(id,0,1);assertThat(result(id,r,a).status()).isEqualTo("FAILED");
        assertThat(stream.gate(id,"reject",a.userId(),r.claimId(),task.entry(),1)).isEqualTo("OK");
        assertThat(redis.opsForValue().get(stream.keys(id).get(1))).isEqualTo("1");
        var ok=tenants.claim(id,tenant(16));worker.batch(id,0,1);assertThat(result(id,ok,tenant(16)).status()).isEqualTo("SUCCESS");
    }
    /** 预热后数据库提交失败时禁止领券，重试发布只初始化从未开放的活动。 */
    @Test void partialPublishAndStopCanBeRetried() {
        var now=redisNow();
        var c=campaigns.save(null,new Draft("发布重试",0L,100L,2,now.minusSeconds(3600),now.plusSeconds(86400),now.plusSeconds(172800),null),owner);
        long id=c.id();opened.add(id);
        sql.execute("CREATE TRIGGER coupon_break_open BEFORE UPDATE ON coupon_campaign FOR EACH ROW BEGIN IF NEW.status='OPEN' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test open rollback'; END IF; END");
        try {
            assertThatThrownBy(()->campaigns.publish(id,owner)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->tenants.claim(id,tenant(61))).isInstanceOf(ResponseStatusException.class);
            redis.delete(stream.keys(id).get(1));
        } finally {sql.execute("DROP TRIGGER coupon_break_open");}
        campaigns.publish(id,owner);var r=tenants.claim(id,tenant(61));campaigns.publish(id,owner);
        assertThat(redis.opsForValue().get(stream.keys(id).get(1))).isEqualTo("1");
        sql.execute("CREATE TRIGGER coupon_break_stop BEFORE UPDATE ON coupon_campaign FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test stop rollback'");
        try {
            assertThatThrownBy(()->campaigns.stop(id,owner)).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(tenants.claim(id,tenant(62)).status()).isEqualTo("ENDED");
        } finally {sql.execute("DROP TRIGGER coupon_break_stop");}
        long cutoff=Long.parseLong(redis.opsForHash().get(stream.keys(id).get(0),"stoppedAt").toString());
        assertThat(campaigns.stop(id,owner).stoppedAt().toEpochMilli()).isEqualTo(cutoff);
        worker.batch(id,0,4);assertThat(result(id,r,tenant(61)).status()).isEqualTo("SUCCESS");
    }
    /** 截止后处理截止前的任务，且租客和其他房东不能读取或管理他人的记录。 */
    @Test void deadlineAndOwnership() throws Exception {
        var end=redisNow().plusSeconds(3);long id=open(2,end).id();var r=tenants.claim(id,tenant(22));
        assertThatThrownBy(()->result(id,r,tenant(23))).isInstanceOf(ResponseStatusException.class);
        var stranger=new BusinessActor(2,Set.of("ROLE_OWNER"));
        assertThatThrownBy(()->campaigns.stop(id,stranger)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->campaigns.repair(id,tenant(22))).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(()->campaigns.save(id,new Draft("变更",0L,1L,8,end.minusSeconds(40),end,end.plusSeconds(30),1L),owner)).isInstanceOf(ResponseStatusException.class);
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(8)).until(()->!redisNow().isBefore(end));
        worker.batch(id,0,2);assertThat(result(id,r,tenant(22)).status()).isEqualTo("SUCCESS");assertThat(tenants.claim(id,tenant(23)).status()).isEqualTo("ENDED");
    }
}
