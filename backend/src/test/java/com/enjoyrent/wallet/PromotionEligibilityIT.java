package com.enjoyrent.wallet;

import com.enjoyrent.booking.dto.BookingContracts.Action;
import com.enjoyrent.booking.dto.BookingContracts.Booking;
import com.enjoyrent.booking.dto.BookingContracts.Create;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Cooperation;
import com.enjoyrent.promotion.dto.PromotionContracts.Decision;
import com.enjoyrent.promotion.dto.PromotionContracts.Offer;
import com.enjoyrent.promotion.dto.PromotionContracts.PostInput;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.wallet.dto.WalletContracts.TopUp;
import com.enjoyrent.wallet.service.WalletDemoService;
import com.enjoyrent.wallet.service.WalletQueryService;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 在随机 MySQL 库中检验身份和启用状态变化对报价、推广来源与预约的影响。
 * 每次服务调用使用自己的事务，拒绝后从已提交记录复核资金、发件箱和原始快照。
 */
@SpringJUnitConfig(WorkflowPersistenceIT.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PromotionEligibilityIT {
    @Autowired JdbcTemplate jdbc;
    @Autowired PromotionService promotion;
    @Autowired BookingService bookings;
    @Autowired WalletDemoService demo;
    @Autowired WalletQueryService wallet;

    private BusinessActor owner;
    private BusinessActor tenant;
    private BusinessActor creator;
    private long identity;
    private long unit;

    /** 每个用例使用独立签约双方、创作者和一套可预约房源，避免历史触达混入。 */
    @BeforeEach
    void setUp() {
        owner = user("OWNER");
        tenant = user("TENANT");
        creator = user("CREATOR");
        identity = verifiedOwner();
        jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)", owner.userId(), identity);
        long property = insert("""
                INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published)
                VALUES(?,?,'ROOM',SHA2(UUID(),256),'APPROVED',TRUE)
                """, owner.userId(), identity);
        unit = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'A')", property);
        jdbc.update("""
                INSERT INTO property_revision(property_id,revision_number,snapshot_json)
                VALUES(?,1,JSON_OBJECT(
                    'input', JSON_OBJECT('title','资格核对房源','city','杭州','photoFileIds',JSON_ARRAY()),
                    'units', JSON_ARRAY(JSON_OBJECT('id',?,'code','A','name','测试房间','monthlyRentFen',200000))))
                """, property, unit);
        demo.topUp(new TopUp("SMALL", UUID.randomUUID()), owner);
    }

    /** 最新触达者与产权人相同时跳过该触达，之前具有独立产权身份的创作者仍然有效。 */
    @Test
    void latestTouchBecomesSelfPromotionAndFallsBackToEarlierEligibleCreator() {
        var earlier = user("CREATOR");
        linkOwner(earlier, verifiedOwner());
        long previous = touch(earlier, tenant, 1800);
        long latest = touch(creator, tenant, 2400);
        linkOwner(creator, identity);

        assertThat(promotion.detail(latest).cardActive()).isFalse();
        assertThat(promotion.touch(latest, tenant)).isFalse();
        assertThat(promotion.detail(previous).cardActive()).isTrue();
        var requested = request(tenant);
        assertThat(requested.source().postId()).isEqualTo(previous);
        assertThat(requested.source().creatorUserId()).isEqualTo(earlier.userId());
        assertThat(accept(requested).source()).isEqualTo(requested.source());
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(1800);
    }

    /** 唯一来源失效后按自然预约处理，不冻结或借用其他创作者的奖励。 */
    @Test
    void onlyTouchBelongsToSameOwnerAtBookingTime() {
        touch(creator, tenant, 2000);
        linkOwner(creator, identity);
        var requested = request(tenant);
        assertThat(requested.source()).isNull();
        assertThat(accept(requested).arrivalReservationId()).isNull();
        assertThat(wallet.summary(owner).frozenFen()).isZero();
    }

    /** 停用不能产生新的合作，拒绝该报价仍然可用，失败的接受不留审计和版本变化。 */
    @Test
    void disabledCreatorCannotBeApprovedButOwnerCanReject() {
        var pending = offer(creator, 2000);
        disable(creator);
        conflict(() -> decide(pending, true), "创作者账号已停用");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_event
                WHERE subject_type='COOPERATION' AND subject_id=? AND action='ACCEPT'
                """, Long.class, pending.id())).isZero();
        assertThat(decide(pending, false).status()).isEqualTo("REJECTED");
    }

    /** 已报价后才取得同一产权人身份的账号也不能与自己合作。 */
    @Test
    void ownerIdentityIsRecheckedBeforeCooperationApproval() {
        var pending = offer(creator, 2000);
        linkOwner(creator, identity);
        conflict(() -> decide(pending, true), "自我推广");
        assertThat(decide(pending, false).status()).isEqualTo("REJECTED");
    }

    /** 租客在预约后与房东绑定了同一产权人，拒绝接受且不产生到场预留或到期消息。 */
    @Test
    void tenantIdentityIsRecheckedBeforeBookingAcceptance() {
        touch(creator, tenant, 2000);
        var requested = request(tenant);
        linkOwner(tenant, identity);
        conflict(() -> accept(requested), "租客已关联该产权人");
        assertNotAccepted(requested);
    }

    /** 预约创建前可以从有效触达中择新，创建后原来源失效则不能偷换成更早的触达。 */
    @Test
    void disabledSourceBlocksAcceptanceWithoutReassigningPendingBooking() {
        touch(user("CREATOR"), tenant, 1700);
        long latest = touch(creator, tenant, 2100);
        var requested = request(tenant);
        assertThat(requested.source().postId()).isEqualTo(latest);
        disable(creator);
        conflict(() -> accept(requested), "原推广授权已失效");
        assertNotAccepted(requested);
    }

    /** 资格变化只阻止新来源，已接受预约的付款、金额、原归属和预留均保留。 */
    @Test
    void disabledCreatorCannotAttractNewBookingsButExistingReservationIsPreserved() {
        long post = touch(creator, tenant, 2000);
        var another = user("TENANT");
        assertThat(promotion.touch(post, another)).isTrue();
        var accepted = accept(request(tenant));
        assertThat(accepted.source().postId()).isEqualTo(post);
        assertThat(accepted.arrivalReservationId()).isNotNull();
        disable(creator);

        assertThat(promotion.touch(post, another)).isFalse();
        assertThat(request(another).source()).isNull();
        var paid = bookings.pay(accepted.id(), tenant);
        assertThat(paid.paymentStatus()).isEqualTo("PAID");
        assertThat(paid.source()).isEqualTo(accepted.source());
        assertThat(paid.arrivalReservationId()).isEqualTo(accepted.arrivalReservationId());
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);
    }

    /** 复核拒绝前后的同一订单、冻结款和消息登记。 */
    private void assertNotAccepted(Booking requested) {
        assertThat(bookings.detail(requested.id(), tenant)).isEqualTo(requested);
        assertThat(wallet.summary(owner).frozenFen()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_outbox WHERE booking_id=?",
                Long.class, requested.id())).isZero();
    }

    /** 通过服务创建合作报价，保留不同来源各自的到场金额。 */
    private Cooperation offer(BusinessActor author, long arrivalFen) {
        return promotion.offer(new Offer(unit, arrivalFen, 30000,
                Instant.now().plus(Duration.ofDays(30)), UUID.randomUUID()), author);
    }

    /** 房东使用报价的原始版本办理接受或拒绝。 */
    private Cooperation decide(Cooperation pending, boolean approve) {
        return promotion.decide(pending.id(), new Decision(pending.version(), approve, "已核对房源及报价"), owner);
    }

    /** 通过正式服务完成合作、发帖和触达，保留服务端选择的合作编号。 */
    private long touch(BusinessActor author, BusinessActor visitor, long arrivalFen) {
        var active = decide(offer(author, arrivalFen), true);
        var post = promotion.publish(new PostInput("测试看房体验", "测试推广正文", List.of(), active.id()), author);
        assertThat(promotion.touch(post.id(), visitor)).isTrue();
        return post.id();
    }

    /** 创建三小时后的看房预约，绝不在输入中指定创作者。 */
    private Booking request(BusinessActor visitor) {
        return bookings.create(new Create(unit, Instant.now().plus(Duration.ofHours(3)), UUID.randomUUID()), visitor);
    }

    /** 使用房东身份和原始预约版本尝试接受。 */
    private Booking accept(Booking booking) {
        return bookings.accept(booking.id(), new Action(booking.version(), "已核对本次接待时间"), owner);
    }

    /** 仅在本次随机库模拟完成双审后的产权绑定和角色授予。 */
    private void linkOwner(BusinessActor actor, long verifiedId) {
        jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)", actor.userId(), verifiedId);
        jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER')", actor.userId());
    }

    /** 以测试账号状态变更模拟运营人员已办妥停用。 */
    private void disable(BusinessActor actor) {
        assertThat(jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?", actor.userId())).isOne();
    }

    /** 在隔离库生成无真实身份信息的产权人。 */
    private long verifiedOwner() {
        return insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(SHA2(UUID(),256),'测试产权人')");
    }

    /** 创建带真实角色记录的独立测试账号。 */
    private BusinessActor user(String role) {
        long id = insert("INSERT INTO app_user(username,password_hash) VALUES(?, 'test-only')",
                "elig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 18));
        jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,?)", id, role);
        return new BusinessActor(id, Set.of("ROLE_" + role));
    }

    /** 从本次插入语句的生成键取得编号，不依赖已有数据或自增初始值。 */
    private long insert(String sql, Object... values) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    /** 业务拒绝必须返回预期的冲突原因，不允许数据库异常代替业务判断。 */
    private void conflict(ThrowingCallable operation, String message) {
        assertThatThrownBy(operation).isInstanceOfSatisfying(ResponseStatusException.class, error -> {
            assertThat(error.getStatusCode().value()).isEqualTo(409);
            assertThat(error.getReason()).contains(message);
        });
    }
}
