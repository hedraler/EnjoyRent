package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.job.BookingJobs;
import com.enjoyrent.booking.mq.*;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.promotion.dto.PromotionContracts;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.wallet.WorkflowPersistenceIT;
import com.enjoyrent.wallet.dto.WalletContracts.TopUp;
import com.enjoyrent.wallet.service.WalletDemoService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

/** 实际 Broker 和随机 MySQL 库。只启动交易组，数据库补查由测试控制并发时刻。 */
class WorkflowDeadlineIT {
    /** 验证意向和奖励的到期任务与业务事务同步写入，并让定时消息、重复投递和数据库补查并发处理同一笔预留，核对只结算一次。 */
    @Test void committedDeadlinesAndRepeatedChecks() throws Exception {
        try (var broker = new IsolatedPropertyTopic("DELAY", "workflow", "consumer");
             var context = new AnnotationConfigApplicationContext()) {
            long timerWindow = broker.timerMaxDelaySeconds();
            assertThat(timerWindow).isGreaterThanOrEqualTo(3600);
            System.out.println("WORKFLOW_BROKER_TIMER_MAX_DELAY_SECONDS=" + timerWindow);
            var race = new BrokerRace();
            context.getBeanFactory().addBeanPostProcessor(race);
            TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                    "app.phase3.enabled=true", "app.booking.mq-enabled=true", "app.booking.async-accept-notice-enabled=false",
                    "app.phase3.topic.workflow=" + broker.topic, "app.phase3.workflow-group=" + broker.group("workflow"),
                    "app.booking.topic=" + broker.topic, "app.booking.group-prefix=" + broker.topic,
                    "app.booking.namesrv=" + broker.namesrv, "app.phase3.send-window-seconds=3600");
            context.register(WorkflowPersistenceIT.Config.class, WorkflowDeadlineDelivery.class, DomainDelivery.class,
                    DomainOutbox.class, RocketMqClients.class, BookingDelivery.class, BookingMq.class, MessageSqlStep.class);
            context.refresh();

            var jdbc = context.getBean(JdbcTemplate.class);
            var db = context.getBean(BusinessStore.class);
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            var source = context.getBean(DataSource.class);
            var scripts = Path.of("../infra/sql");
            if (!scripts.toFile().isDirectory()) scripts = Path.of("infra/sql");
            for (String file : List.of("create_domain_event_outbox.sql","migrate_phase3_outbox.sql",
                    "migrate_workflow_due_indexes.sql","migrate_workflow_due_indexes.sql")) {
                new ResourceDatabasePopulator(new FileSystemResource(scripts.resolve(file))).execute(source);
            }
            var clients = context.getBean(RocketMqClients.class);
            clients.start();
            await().atMost(Duration.ofSeconds(30)).until(clients::isReady);
            var bookings = context.getBean(BookingService.class);
            var leases = context.getBean(LeaseService.class);
            var rewards = context.getBean(RewardService.class);
            var promotion = context.getBean(PromotionService.class);
            var jobs = new BookingJobs(db, bookings, leases, rewards, context.getBean(RentService.class));
            var json = context.getBean(ObjectMapper.class);
            var route = context.getBean("workflowDeadlineSubscription", RocketSubscription.class);

            BusinessActor owner = actor(tx, db, "OWNER"), tenant = actor(tx, db, "TENANT"),
                    creator = actor(tx, db, "CREATOR"), admin = actor(tx, db, "ADMIN");
            long unit = tx.execute(t -> {
                long verified = db.insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(REPEAT('7',64),'测试房东')");
                db.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)",owner.userId(),verified);
                long home = db.insert("INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published) VALUES(?,?,'WHOLE',REPEAT('3',64),'APPROVED',true)", owner.userId(), verified);
                long id = db.insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'WHOLE')",home);
                db.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,JSON_OBJECT('input',JSON_OBJECT('title','到期测试房源'),'units',JSON_ARRAY(JSON_OBJECT('id',?))))",home,id);
                return id;
            });
            var offer = promotion.offer(new PromotionContracts.Offer(unit, 2000, 10000,
                    Instant.now().plus(Duration.ofDays(4)), UUID.randomUUID()), creator);
            promotion.decide(offer.id(), new PromotionContracts.Decision(offer.version(),true,"接受报价"),owner);
            var post = promotion.publish(new PromotionContracts.PostInput("测试房间","介绍",List.of(),offer.id()),creator);
            context.getBean(WalletDemoService.class).topUp(new TopUp("LARGE",UUID.randomUUID()), owner);
            promotion.touch(post.id(), tenant);
            jdbc.execute("CREATE TABLE fixture_payment_deadline(booking_id BIGINT PRIMARY KEY, proposed TIMESTAMP(3))");
            jdbc.execute("""
                    CREATE TRIGGER fixture_payment_due BEFORE UPDATE ON booking FOR EACH ROW BEGIN
                      IF OLD.status='REQUESTED' AND NEW.status='ACCEPTED' THEN
                        INSERT INTO fixture_payment_deadline VALUES(NEW.id,NEW.payment_deadline);
                        SET NEW.payment_deadline=UTC_TIMESTAMP(3)+INTERVAL 8 SECOND;
                      END IF;
                    END
                    """);
            var booked = bookings.create(new Create(unit, Instant.now().plusSeconds(10800), UUID.randomUUID()),tenant);
            var accepted = bookings.accept(booked.id(), new Action(booked.version(),"确认时间"),owner);
            Instant proposed = db.one("SELECT proposed FROM fixture_payment_deadline WHERE booking_id=?",accepted.id()).time("proposed");
            assertThat(Duration.between(Instant.now(),proposed).toSeconds()).isBetween(890L,900L);
            bookings.pay(booked.id(),tenant);
            jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=?", booked.id());
            var code = bookings.code(booked.id(), tenant);
            var arrived = bookings.verify(booked.id(), new Verify(bookings.detail(booked.id(),owner).version(),code.code()),owner);

            jdbc.execute("CREATE TRIGGER fixture_reject_due BEFORE INSERT ON domain_event_outbox FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='isolated failure'");
            try {
                assertThatThrownBy(() -> leases.create(arrived.id(),new Action(arrived.version(),"确认意向"),owner))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class);
                assertThat(db.count("SELECT COUNT(*) FROM lease_intent WHERE booking_id=?",arrived.id())).isZero();
            } finally { jdbc.execute("DROP TRIGGER fixture_reject_due"); }
            var intent = leases.create(arrived.id(),new Action(arrived.version(),"确认意向"),owner);
            var initial = rewards.list(owner,1,10).items().getFirst();
            String intentKey = key("INTENT_DUE",intent.id(),intent.deadline());
            String oldKey = key("REWARD_DUE",initial.id(),initial.eligibleAt());
            assertThat(Duration.between(Instant.now(),intent.deadline()).toSeconds()).isBetween(86385L,86400L);
            assertThat(Duration.between(Instant.now(),initial.eligibleAt()).toSeconds()).isBetween(172785L,172800L);
            assertThat(db.count("SELECT COUNT(*) FROM domain_event_outbox WHERE status='PENDING' AND event_id IN (?,?)",oldKey,intentKey)).isEqualTo(2);
            assertThat(receive(route,json,intentKey,"INTENT_DUE")).isFalse();
            var ownerConfirm = leases.confirm(intent.id(),new Confirm(intent.version(),true,true,List.of(proof(tx,db,owner))),owner);
            var tenantConfirm = leases.confirm(intent.id(),new Confirm(ownerConfirm.version(),true,true,List.of(proof(tx,db,tenant))),tenant);
            assertThat(tenantConfirm.status()).isEqualTo("REVIEW");
            assertThat(receive(route,json,intentKey,"INTENT_DUE")).isTrue();
            assertThat(leases.detail(intent.id(),owner).status()).isEqualTo("REVIEW");
            leases.dispute(intent.id(),new Action(tenantConfirm.version(),"意向存在争议"),owner);
            assertThat(receive(route,json,intentKey,"INTENT_DUE")).isTrue();
            assertThat(leases.detail(intent.id(),owner).status()).isEqualTo("DISPUTED");

            rewards.dispute(initial.id(), new Action(initial.version(), "到场事实待核实"), owner);
            assertThat(receive(route,json,oldKey,"REWARD_DUE")).isTrue();
            var firstDispute = rewards.ownerDetail(initial.id(), owner);
            rewards.review(initial.id(), new Decision(firstDispute.version(), true, "独立审核重新给予异议期"), admin);
            var reset = rewards.list(owner,1,10).items().getFirst();
            assertThat(reset.eligibleAt()).isAfter(initial.eligibleAt());
            assertThat(Duration.between(Instant.now(),reset.eligibleAt()).toSeconds()).isBetween(172785L,172800L);
            assertThat(receive(route,json,oldKey,"REWARD_DUE")).isTrue();
            assertThat(receive(route,json,key("REWARD_DUE",reset.id(),reset.eligibleAt()),"REWARD_DUE")).isFalse();

            rewards.dispute(reset.id(), new Action(reset.version(), "再次复核到期时间"), owner);
            // 在本轮独立库压缩一次重排期限。正式复核方法读取落库时间并随事务写出该时间。
            jdbc.execute("""
                    CREATE TRIGGER fixture_due BEFORE UPDATE ON reward_claim FOR EACH ROW
                    SET NEW.eligible_at=IF(OLD.status='DISPUTED' AND NEW.status='WAITING',
                       UTC_TIMESTAMP(3)+INTERVAL 4 SECOND,NEW.eligible_at)
                    """);
            var secondDispute = rewards.ownerDetail(reset.id(), owner);
            assertThat(secondDispute.version()).isGreaterThan(firstDispute.version());
            rewards.review(initial.id(), new Decision(secondDispute.version(), true, "第二次核实条件成立"), admin);
            var accelerated = rewards.list(owner,1,10).items().getFirst();
            String dueKey = key("REWARD_DUE",initial.id(),accelerated.eligibleAt());
            race.key.set(dueKey);
            await().atMost(Duration.ofSeconds(15)).until(() -> db.count(
                    "SELECT COUNT(*) FROM domain_event_outbox WHERE event_id=? AND status='SENT'", dueKey)==1);
            assertThat(race.brokerDelivery.await(25,TimeUnit.SECONDS)).as("真实定时消息进入消费组").isTrue();
            assertThat(db.count("SELECT COUNT(*) FROM reward_claim WHERE id=? AND status='WAITING'",initial.id())).isOne();
            // 真实定时消费者、同一时刻的业务补查及两种重复消息竞争同一笔预留。
            try (var pool = Executors.newFixedThreadPool(3)) {
                var scan = pool.submit(() -> { race.go.await(); jobs.scan(); return true; });
                var old = pool.submit(() -> { race.go.await(); return receive(route,json,oldKey,"REWARD_DUE"); });
                var replay = pool.submit(() -> { race.go.await(); return receive(route,json,dueKey,"REWARD_DUE"); });
                race.go.countDown();
                for (var work : List.of(scan,old,replay)) assertThat(work.get(10,TimeUnit.SECONDS)).isTrue();
            }
            assertThat(race.brokerAck.await(12,TimeUnit.SECONDS)).isTrue();
            assertThat(db.count("SELECT COUNT(*) FROM operation_event WHERE subject_type='REWARD' AND subject_id=? AND action='SETTLE'",initial.id())).isOne();
            assertThat(db.count("SELECT COUNT(*) FROM wallet_transaction WHERE business_key IN (?,?)",
                    "REWARD_"+initial.id()+"_NET", "REWARD_"+initial.id()+"_FEE")).isEqualTo(2);
            assertThat(db.count("SELECT COUNT(*) FROM wallet_reservation WHERE settlement_key=? AND status='SETTLED'", "REWARD_"+initial.id())).isOne();
            System.out.println("WORKFLOW_V3 actualBrokerSettlement=1 rewardNetAndFeeEntries=2 oldDeadlineAck=true activeWindowEarlyAck=false");
            realPaymentTimeout(bookings,context,db,owner,unit,post.id(),tx);
            var disputed = leases.detail(intent.id(),admin);
            var active = leases.review(intent.id(),new Decision(disputed.version(),true,"核对双方签约与首租凭证"),admin);
            assertThat(active.status()).isEqualTo("ACTIVE");
            assertThat(receive(route,json,intentKey,"INTENT_DUE")).isTrue();
            assertThat(leases.detail(intent.id(),owner).status()).isEqualTo("ACTIVE");
            var deal = db.one("SELECT id,eligible_at FROM reward_claim WHERE intent_id=? AND kind='DEAL_REWARD'", intent.id());
            assertThat(db.count("SELECT COUNT(*) FROM domain_event_outbox WHERE event_id=? AND deliver_at=? AND status='PENDING'",
                    key("REWARD_DUE",deal.number("id"),deal.time("eligible_at")),java.sql.Timestamp.from(deal.time("eligible_at")))).isOne();
        }
    }

    /** 分别创建未付和已付预约，向真实 Broker 重发超时消息，检查仅释放一次未付款预留且已付款流水不变。 */
    private void realPaymentTimeout(BookingService bookings, AnnotationConfigApplicationContext context, BusinessStore db,
                                    BusinessActor owner,long unit,long post,TransactionTemplate tx) throws Exception {
        var lateTenant = actor(tx,db,"TENANT");
        context.getBean(PromotionService.class).touch(post,lateTenant);
        var unpaid=bookings.create(new Create(unit,Instant.now().plusSeconds(7200),UUID.randomUUID()),lateTenant);
        bookings.accept(unpaid.id(),new Action(unpaid.version(),"确认预约时间"),owner);
        var paidTenant = actor(tx,db,"TENANT");
        var paid = bookings.create(new Create(unit,Instant.now().plusSeconds(7300),UUID.randomUUID()),paidTenant);
        bookings.accept(paid.id(),new Action(paid.version(),"确认接待时间"),owner);
        bookings.pay(paid.id(),paidTenant);
        await().atMost(Duration.ofSeconds(25)).until(() -> db.count("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='MQ_TIMEOUT_CHECK'",paid.id())>0);
        assertThat(bookings.detail(paid.id(),paidTenant).status()).isEqualTo("PAID");
        await().atMost(Duration.ofSeconds(25)).until(() -> db.count("SELECT COUNT(*) FROM booking WHERE id=? AND status='EXPIRED'",unpaid.id())==1);
        var outbox=context.getBean(BookingOutbox.class);
        var mq=context.getBean(BookingMq.class);
        var duplicate=new BookingOutbox.Task(unpaid.id(),null);
        mq.send(duplicate,outbox.load(duplicate));
        await().atMost(Duration.ofSeconds(20)).until(() -> db.count("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='MQ_TIMEOUT_CHECK'",unpaid.id())>=2);
        assertThat(db.count("SELECT COUNT(*) FROM wallet_transaction WHERE business_key=? AND kind='RELEASE' AND amount_fen=2000","BOOKING_"+unpaid.id())).isOne();
        assertThat(db.count("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=? AND kind='PAY' AND amount_fen=5000",paid.id())).isOne();
        System.out.println("BOOKING_V3 duplicateTimeoutRelease=1 paidDepositRows=1");
    }

    /** 用任务类型、业务编号和毫秒截止时间构造事件键，区分重排前后的到期任务。 */
    private static String key(String type,long id,Instant time) { return type + ":" + id + ":" + time.toEpochMilli(); }
    /** 按发件箱引用格式将指定事件交给实际订阅处理器，返回本次消费是否应当确认。 */
    private static boolean receive(RocketSubscription route,ObjectMapper json,String key,String type) {
        return route.handler().receive(key,json.writeValueAsBytes(new DomainOutbox.Reference(key,type,1)));
    }

    /** 控制真实到期消费者首次处理目标消息的时机，便于与补查和重复消息同时竞争。分别记录消息到达和处理成功。 */
    private static final class BrokerRace implements BeanPostProcessor {
        final AtomicReference<String> key = new AtomicReference<>();
        final AtomicBoolean firstDelivery = new AtomicBoolean();
        final CountDownLatch brokerDelivery = new CountDownLatch(1), go = new CountDownLatch(1), brokerAck = new CountDownLatch(1);

        /** 只包装工作流到期订阅，首条匹配的消息等待测试放行，其他消息直接交给原处理器。 */
        @Override public Object postProcessAfterInitialization(Object bean,String name) {
            if (!"workflowDeadlineSubscription".equals(name)) return bean;
            var route = (RocketSubscription) bean;
            return new RocketSubscription(route.topic(),route.tag(),route.group(),route.receiptLog(),(k, body) -> {
                if (!k.equals(key.get()) || !firstDelivery.compareAndSet(false,true)) return route.handler().receive(k,body);
                brokerDelivery.countDown();
                try {
                    if (!go.await(20,TimeUnit.SECONDS)) throw new AssertionError("未释放交易测试屏障");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                boolean result = route.handler().receive(k,body);
                if (result) brokerAck.countDown();
                return result;
            });
        }
    }
    /** 在独立事务中创建指定角色的测试账号，返回与持久化角色一致的业务身份。 */
    private static BusinessActor actor(TransactionTemplate tx, BusinessStore db,String role) {
        return tx.execute(t -> {
            long id=db.insert("INSERT INTO app_user(username,password_hash) VALUES(?,'fixture')", "due_"+UUID.randomUUID().toString().substring(0,12));
            db.update("INSERT INTO user_role(user_id,role) VALUES(?,?)",id,role);
            return new BusinessActor(id,Set.of("ROLE_"+role));
        });
    }

    /** 为提交人在隔离库创建可用的私有租赁凭证记录，供双方分别确认意向。 */
    private static long proof(TransactionTemplate tx,BusinessStore db,BusinessActor actor) {
        return tx.execute(t -> db.insert("""
                INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,visibility,purpose,status,sha256)
                VALUES(?,?,'proof.png','image/png',1,'PRIVATE','LEASE_EVIDENCE','READY',REPEAT('0',64))
                """,actor.userId(),"private/"+UUID.randomUUID()+".png"));
    }
}
