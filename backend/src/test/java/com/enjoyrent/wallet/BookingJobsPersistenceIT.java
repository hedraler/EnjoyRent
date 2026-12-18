package com.enjoyrent.wallet;

import com.enjoyrent.booking.job.BookingJobs;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RentService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.dto.WalletContracts.Purpose;
import com.enjoyrent.wallet.dto.WalletContracts.TopUp;
import com.enjoyrent.wallet.service.WalletDemoService;
import com.enjoyrent.wallet.service.WalletLedgerService;
import com.enjoyrent.wallet.service.WalletQueryService;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 在独立 MySQL 库中验证到期补查能越过整页失败任务，并在故障解除后重试。
 * 测试手动触发补查，各业务方法使用真实事务，资金预留、结算和核对均调用正式服务。
 */
@SpringJUnitConfig(WorkflowPersistenceIT.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class BookingJobsPersistenceIT {
    @Autowired BusinessStore db;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired BookingService bookings;
    @Autowired LeaseService leases;
    @Autowired RewardService rewards;
    @Autowired RentService rents;
    @Autowired WalletDemoService demo;
    @Autowired WalletLedgerService ledger;
    @Autowired WalletQueryService wallet;
    private BookingJobs jobs;
    private TransactionTemplate setup;

    /** 每个用例独立构建补查实例，测试数据先提交，避免外层事务掩盖单条失败与回滚。 */
    @BeforeEach
    void prepare() {
        jobs = new BookingJobs(db, bookings, leases, rewards, rents);
        setup = new TransactionTemplate(transactions);
    }

    /** 前一百笔各有一方停用，第 101 笔仍应首次扫描结算。逐方启用后，只能结算仍有效的原预留。 */
    @Test
    void disabledPayersAndRecipientsDoNotHideEligibleRewards() {
        Home disabled = setup.execute(status -> home());
        Home active = setup.execute(status -> home());
        BusinessActor creator = setup.execute(status -> user("CREATOR"));
        BusinessActor blocked = setup.execute(status -> user("CREATOR"));
        BusinessActor admin = setup.execute(status -> user("ADMIN"));
        demo.topUp(new TopUp("LARGE", UUID.randomUUID()), disabled.owner());
        demo.topUp(new TopUp("LARGE", UUID.randomUUID()), active.owner());
        setup.executeWithoutResult(status -> {
            for (int i = 0; i < 50; i++) {
                reward(disabled, creator);
                reward(active, blocked);
            }
            reward(active, creator);
            db.update("UPDATE app_user SET enabled=FALSE WHERE id IN (?,?)", disabled.owner().userId(), blocked.userId());
        });

        jobs.scan();
        assertThat(db.count("SELECT COUNT(*) FROM reward_claim WHERE status='WAITING'")).isEqualTo(100);
        assertThat(db.count("""
                SELECT COUNT(*) FROM reward_claim WHERE status='SETTLED' AND owner_user_id=? AND creator_user_id=?
                """, active.owner().userId(), creator.userId())).isOne();
        assertThat(wallet.summary(disabled.owner()).frozenFen()).isEqualTo(50_000);
        assertThat(wallet.summary(active.owner()).frozenFen()).isEqualTo(50_000);
        assertThat(wallet.summary(creator).availableFen()).isEqualTo(994);
        assertThat(wallet.summary(blocked).availableFen()).isZero();

        jdbc.update("UPDATE app_user SET enabled=TRUE WHERE id=?", blocked.userId());
        jobs.scan();
        assertThat(db.count("SELECT COUNT(*) FROM reward_claim WHERE status='WAITING'")).isEqualTo(50);
        assertThat(wallet.summary(active.owner()).frozenFen()).isZero();
        assertThat(wallet.summary(disabled.owner()).frozenFen()).isEqualTo(50_000);
        assertThat(wallet.summary(blocked).availableFen()).isEqualTo(50 * 994);

        jdbc.update("UPDATE app_user SET enabled=TRUE WHERE id=?", disabled.owner().userId());
        jobs.scan();
        jobs.scan();
        assertThat(db.count("SELECT COUNT(*) FROM reward_claim WHERE status='SETTLED'")).isEqualTo(101);
        assertThat(db.count("SELECT COUNT(*) FROM wallet_reservation WHERE status='SETTLED'")).isEqualTo(101);
        assertThat(db.count("SELECT COUNT(*) FROM wallet_transaction WHERE kind IN ('REWARD_NET','REWARD_FEE')"))
                .isEqualTo(202);
        assertThat(wallet.summary(disabled.owner()).frozenFen()).isZero();
        assertThat(wallet.summary(creator).availableFen()).isEqualTo(51 * 994);
        for (var actor : Set.of(disabled.owner(), active.owner(), creator, blocked)) {
            assertThat(wallet.reconcile(actor.userId(), admin).consistent()).isTrue();
        }
    }

    /** 一百条相同到期时间的任务持续回滚，下一次必须越过它们。故障解除后回到首批，重复执行不重复记审计。 */
    @Test
    void failedFullPageDoesNotStarveFollowingBookingsOrLoseRetries() {
        Home home = setup.execute(status -> home());
        long last = setup.execute(status -> {
            long id = 0;
            for (int i = 0; i < 101; i++) {
                id = booking(home, "ACCEPTED");
            }
            db.update("UPDATE booking SET payment_deadline=UTC_TIMESTAMP(3)-INTERVAL 1 MINUTE WHERE property_id=?",
                    home.property());
            return id;
        });
        jdbc.execute("""
                CREATE TRIGGER fixture_reject_timeout BEFORE UPDATE ON booking FOR EACH ROW
                BEGIN
                    IF OLD.id < %d AND NEW.status='EXPIRED' THEN
                        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture_reject_timeout';
                    END IF;
                END
                """.formatted(last));
        try {
            jobs.scan();
            assertThat(db.count("SELECT COUNT(*) FROM booking WHERE status='ACCEPTED'")).isEqualTo(101);
            jobs.scan();
            assertThat(db.count("SELECT COUNT(*) FROM booking WHERE status='EXPIRED' AND id=?", last)).isOne();
            assertThat(db.count("SELECT COUNT(*) FROM booking WHERE status='ACCEPTED'")).isEqualTo(100);
        } finally {
            jdbc.execute("DROP TRIGGER fixture_reject_timeout");
        }
        jobs.scan();
        jobs.scan();
        assertThat(db.count("SELECT COUNT(*) FROM booking WHERE status='EXPIRED'")).isEqualTo(101);
        assertThat(db.count("""
                SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND action='PAYMENT_TIMEOUT'
                """)).isEqualTo(101);
    }

    /** 按预约创建真实到场资金预留，再将对应的待结算记录放到已过异议期的测试时点。 */
    private void reward(Home home, BusinessActor creator) {
        long booking = booking(home, "ARRIVED");
        long owner = home.owner().userId();
        long hold = ledger.reserve(owner, Purpose.ARRIVAL_REWARD, "BOOKING_" + booking, 1_000).id();
        db.update("UPDATE booking SET arrival_reservation_id=? WHERE id=?", hold, booking);
        db.update("""
                INSERT INTO reward_claim(booking_id,kind,owner_user_id,creator_user_id,reservation_id,
                                         gross_fen,fee_fen,net_fen,eligible_at)
                SELECT id,'ARRIVAL_REWARD',?,?,?,1000,6,994,arrived_at+INTERVAL 48 HOUR
                FROM booking WHERE id=?
                """, owner, creator.userId(), hold, booking);
    }

    /** 为每笔预约分配独立租客，使同一套房的到场记录不会复用同一租客的奖励窗口。 */
    private long booking(Home home, String state) {
        long tenant = user("TENANT").userId();
        return db.insert("""
                INSERT INTO booking(unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,
                                    request_id,starts_at,status,property_snapshot_json,arrived_at,payment_deadline,created_at)
                VALUES(?,?,?,?,?,UUID(),IF(?='ARRIVED',UTC_TIMESTAMP(3)-INTERVAL 3 DAY,UTC_TIMESTAMP(3)+INTERVAL 1 DAY),
                       ?,JSON_OBJECT('title','补查测试住房'),IF(?='ARRIVED',UTC_TIMESTAMP(3)-INTERVAL 3 DAY,NULL),
                       UTC_TIMESTAMP(3)-INTERVAL 4 DAY,UTC_TIMESTAMP(3)-INTERVAL 5 DAY)
                """, home.unit(), home.property(), tenant, home.owner().userId(), home.identity(), state, state, state);
    }

    /** 创建带稳定产权身份、当前版本和出租单元的独立房源，供交易服务正常获取房源锁。 */
    private Home home() {
        BusinessActor owner = user("OWNER");
        long identity = db.insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(SHA2(UUID(),256),'补查房东')");
        db.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)", owner.userId(), identity);
        long property = db.insert("""
                INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published)
                VALUES(?,?,'WHOLE',SHA2(UUID(),256),'APPROVED',TRUE)
                """, owner.userId(), identity);
        long unit = db.insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'WHOLE')", property);
        db.update("""
                INSERT INTO property_revision(property_id,revision_number,snapshot_json)
                VALUES(?,1,JSON_OBJECT('input',JSON_OBJECT('title','补查测试住房'),'units',JSON_ARRAY(JSON_OBJECT('id',?))))
                """, property, unit);
        return new Home(owner, identity, property, unit);
    }

    /** 仅在随机测试库创建角色和无登录能力的测试账号。 */
    private BusinessActor user(String role) {
        long id = db.insert("INSERT INTO app_user(username,password_hash) VALUES(REPLACE(UUID(),'-',''),'test-only')");
        db.update("INSERT INTO user_role(user_id,role) VALUES(?,?)", id, role);
        return new BusinessActor(id, Set.of("ROLE_" + role));
    }

    /** 保存同一套测试房源的四项外键，防止构造预约时混用不同房东的资料。 */
    private record Home(BusinessActor owner, long identity, long property, long unit) { }
}
