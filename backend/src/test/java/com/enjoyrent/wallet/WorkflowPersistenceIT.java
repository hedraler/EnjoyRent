package com.enjoyrent.wallet;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.booking.dto.BookingContracts;
import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.booking.service.BookingRescheduleService;
import com.enjoyrent.booking.service.DepositService;
import com.enjoyrent.booking.service.LeaseService;
import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.common.business.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.mapper.FileObjectMapper;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.promotion.dto.*;
import com.enjoyrent.promotion.service.*;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.support.SupportContracts;
import com.enjoyrent.wallet.dto.WalletContracts.TopUp;
import com.enjoyrent.wallet.mapper.*;
import com.enjoyrent.wallet.service.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import javax.sql.DataSource;
import static com.enjoyrent.support.ChatScope.OWNER;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 推广至成交的真实MySQL事务测试，验证来源固定、到场去重、独立账款和奖励拆分。仅启动数据库与服务组件，使用随机独立库，不启动HTTP服务器、不向业务库写测试资金。 */
@SpringJUnitConfig({WorkflowPersistenceIT.Config.class,BookingRescheduleService.class})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
public class WorkflowPersistenceIT {
    @Autowired BookingRescheduleService reschedules;
    @Autowired PromotionService promotion;
    @Autowired DiscoveryService discovery;
    @Autowired CreatorWorkspaceService creatorWorkspace;
    @Autowired CreatorManagementService creatorManagement;

    /** 直接改约、付款前协商、已付后协商都保留原归因、付款期限与唯一资金记录。 */
    @Test void reschedulingRequiresConsentAfterAcceptanceAndNeverRenewsBudgetOrDeadline() {
        var starts=Instant.now().plus(Duration.ofHours(4)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        long promoted=post(unit,2000,100000,creator);
        promotion.touch(promoted,tenant);
        demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);
        var input=new Create(unit,starts,UUID.randomUUID());
        Booking created=bookings.create(input,tenant);
        long id=created.id();
        var direct=new Reschedule(created.version(),starts.plusSeconds(3600),"租客改约到稍晚的时段");
        status(404,()->reschedules.request(id,direct,owner));
        status(404,()->reschedules.request(id,direct,creator));
        status(400,()->reschedules.request(id,new Reschedule(0L,starts,"重复时间"),tenant));
        status(400,()->reschedules.request(id,new Reschedule(0L,Instant.now(),"临近时间"),tenant));
        status(400,()->reschedules.request(id,new Reschedule(0L,starts.plus(Duration.ofDays(60)),"超出期限"),tenant));
        Booking changed=reschedules.request(id,direct,tenant);
        assertThat(changed.startsAt()).isEqualTo(direct.startsAt());
        assertThat(changed.reschedule()).isNull();
        assertThat(bookings.create(input,tenant).id()).isEqualTo(id);
        status(409,()->bookings.create(new Create(unit,direct.startsAt(),input.requestId()),tenant));
        Booking accepted=bookings.accept(id,action(changed.version()),owner);
        var ask=new Reschedule(accepted.version(),starts.plusSeconds(7200),"房东希望错开交接");
        var waiting=reschedules.request(id,ask,owner);
        assertThat(waiting.reschedule().proposedByUserId()).isEqualTo(owner.userId());
        assertThat(waiting.startsAt()).isEqualTo(direct.startsAt());
        assertThat(bookings.personalList(tenant,"tenant",1,5).items().getFirst().reschedule()).isEqualTo(waiting.reschedule());
        assertThat(bookings.detail(id,creator).reschedule()).isNull();
        assertThat(bookings.personalList(new BusinessActor(creator.userId(),Set.of("ROLE_CREATOR","ROLE_ADMIN")),
                "creator",1,5).items().getFirst().reschedule()).isNull();
        status(403,()->reschedules.decide(id,"accept",waiting.version(),owner));
        status(403,()->reschedules.decide(id,"cancel",waiting.version(),tenant));
        status(404,()->reschedules.decide(id,"accept",waiting.version(),admin));
        status(409,()->reschedules.decide(id,"reject",accepted.version(),tenant));
        status(409,()->reschedules.request(id,new Reschedule(waiting.version(),starts,"覆盖未处理的提议"),tenant));
        var agreed=reschedules.decide(id,"accept",waiting.version(),tenant);
        assertThat(agreed.startsAt()).isEqualTo(ask.startsAt());
        assertThat(agreed.paymentDeadline()).isEqualTo(accepted.paymentDeadline());
        assertThat(agreed.arrivalReservationId()).isEqualTo(accepted.arrivalReservationId());
        var paid=bookings.pay(id,tenant);
        bookings.code(id,tenant);
        var proposal=reschedules.request(id,new Reschedule(paid.version(),starts,"调整到原时段"),tenant);
        var rejected=reschedules.decide(id,"reject",proposal.version(),owner);
        assertThat(rejected.reschedule()).isNull();
        assertThat(rejected.startsAt()).isEqualTo(ask.startsAt());
        var withdraw=reschedules.request(id,new Reschedule(rejected.version(),starts,"再议原时段"),owner);
        var withdrawn=reschedules.decide(id,"cancel",withdraw.version(),owner);
        assertThat(withdrawn.startsAt()).isEqualTo(ask.startsAt());
        var acceptedAgain=reschedules.request(id,new Reschedule(withdrawn.version(),starts,"双方沟通后确定"),tenant);
        var result=reschedules.decide(id,"accept",acceptedAgain.version(),owner);
        assertThat(result.startsAt()).isEqualTo(starts);
        assertThat(result.paymentStatus()).isEqualTo("PAID");
        assertThat(result.source()).isEqualTo(created.source());
        assertThat(result.paymentDeadline()).isEqualTo(accepted.paymentDeadline());
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);
        assertThat(support.myDeposits(tenant,1,10).total()).isOne();
        assertThat(jdbc.queryForObject("SELECT arrival_code_hash IS NULL AND code_expires_at IS NULL FROM booking WHERE id=?",
                Boolean.class,id)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_outbox WHERE booking_id=?",Long.class,id)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM notification n JOIN operation_event e ON e.id=n.event_id
                WHERE n.subject_type='BOOKING' AND n.subject_id=? AND e.action='RESCHEDULE_ACCEPTED'
                """,Long.class,id)).isEqualTo(2);
    }

    /** 付款与确认改约同时到达时，旧版本可以重试，资金、期限和来源不能被改写。 */
    @Test void paymentRacingWithRescheduleRetainsOriginalDeadlineAndSingleDeposit() throws Exception {
        var accepted=accepted(unit,tenant,2000,0);
        long id=accepted.id();
        var requestedTime=accepted.startsAt().plusSeconds(1800);
        var pending=reschedules.request(id,new Reschedule(accepted.version(),requestedTime,"请调整到晚半小时"),tenant);
        var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var agree=pool.submit(()->{
                gate.await();
                try {reschedules.decide(id,"accept",pending.version(),owner);return 200;}
                catch(ResponseStatusException conflict){return conflict.getStatusCode().value();}
            });
            var pay=pool.submit(()->{gate.await();return bookings.pay(id,tenant);});
            gate.countDown();
            assertThat(pay.get(15,TimeUnit.SECONDS).paymentStatus()).isEqualTo("PAID");
            int result=agree.get(15,TimeUnit.SECONDS);
            assertThat(result).isIn(200,409);
            if(result==409){
                var latest=bookings.detail(id,owner);
                assertThat(latest.reschedule()).isNotNull();
                reschedules.decide(id,"accept",latest.version(),owner);
            }
        }
        var completed=bookings.detail(id,tenant);
        assertThat(completed.startsAt()).isEqualTo(requestedTime);
        assertThat(completed.paymentDeadline()).isEqualTo(accepted.paymentDeadline());
        assertThat(completed.paymentStatus()).isEqualTo("PAID");
        assertThat(completed.source()).isEqualTo(accepted.source());
        assertThat(completed.reschedule()).isNull();
        assertThat(support.myDeposits(tenant,1,10).total()).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=?
                AND action='RESCHEDULE_ACCEPTED'
                """,Long.class,id)).isOne();
        assertThat(wallet.reconcile(owner.userId(),admin).consistent()).isTrue();
    }

    /** 过期提议允许重新发起，临近看房取消时保留核查材料和原预约。 */
    @Test void staleProposalDoesNotBlockNextTimeAndLateCancellationProtectsReviewMaterials() {
        var accepted=accepted(unit,tenant,2000,0);
        var paid=bookings.pay(accepted.id(),tenant);
        long id=paid.id();
        var waiting=reschedules.request(id,new Reschedule(paid.version(),paid.startsAt().plusSeconds(3600),"协商时间"),owner);
        jdbc.update("UPDATE booking_reschedule SET starts_at=UTC_TIMESTAMP(3)+INTERVAL 5 MINUTE WHERE booking_id=?",id);
        assertThat(bookings.detail(id,tenant).reschedule()).isNull();
        status(409,()->reschedules.decide(id,"accept",waiting.version(),tenant));
        var next=reschedules.request(id,new Reschedule(waiting.version(),paid.startsAt().plusSeconds(7200),"另一可选时间"),owner);
        assertThat(next.reschedule()).isNotNull();
        jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3)+INTERVAL 90 MINUTE WHERE id=?",id);
        var review=bookings.cancel(id,new Action(next.version(),"临时需要协商，说明仅当事人可见"),tenant);
        assertThat(review.status()).isEqualTo("REVIEW");
        assertThat(review.paymentStatus()).isEqualTo("PAID");
        assertThat(review.reschedule()).isNull();
        assertThat(bookings.detail(id,creator).reviewReason()).isEmpty();
        status(400,()->bookings.review(id,new Review(review.version(),"REFUND","核实独立凭证和本次退款请求",List.of(evidence(tenant))),admin));
        var result=bookings.review(id,new Review(review.version(),"REFUND","核".repeat(1000),List.of(evidence(admin))),admin);
        assertThat(result.paymentStatus()).isEqualTo("REFUNDED");
        assertThat(result.reviewReason()).hasSize(1000);
        assertThat(wallet.summary(owner).frozenFen()).isZero();
    }

    /** 超时和取消使改约失效，不能借由改约续期，也不能重发同一次退款的通知。 */
    @Test void expiredAcceptedAndCancelledBookingsCannotBeRescheduledOrRefundedTwice() {
        var accepted=accepted(unit,tenant,2000,0);
        long id=accepted.id();
        var proposal=reschedules.request(id,new Reschedule(accepted.version(),accepted.startsAt().plusSeconds(1800),"请求提前协调"),owner);
        jdbc.update("UPDATE booking SET payment_deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",id);
        status(409,()->reschedules.decide(id,"accept",proposal.version(),tenant));
        assertThat(bookings.timeout(id)).isTrue();
        assertThat(bookings.detail(id,tenant).reschedule()).isNull();
        assertThat(wallet.summary(owner).frozenFen()).isZero();
        var retry=bookings.accept(create(unit,tenant).id(),action(0),owner);
        var paid=bookings.pay(retry.id(),tenant);
        var req=reschedules.request(paid.id(),new Reschedule(paid.version(),paid.startsAt().plusSeconds(1800),"请求另约时间"),tenant);
        var cancelled=bookings.cancel(paid.id(),action(req.version()),owner);
        assertThat(cancelled.reschedule()).isNull();
        assertThat(cancelled.paymentStatus()).isEqualTo("REFUNDED");
        status(409,()->reschedules.decide(paid.id(),"accept",cancelled.version(),owner));
        var last=bookings.accept(create(unit,tenant).id(),action(0),owner);
        var arrived=arrive(last,tenant);
        bookings.notRenting(arrived.id(),action(arrived.version()),tenant);
        bookings.notRenting(arrived.id(),action(arrived.version()),tenant);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='NOT_RENTING'
                """,Long.class,arrived.id())).isOne();
    }

    /** 逐项对照正式详情和报价，核对不同页长下的统计、顺序和同一事务内的查询上限。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 8})
    void creatorPagesKeepDetailsAndBoundQueries(int size) {
        List<Long> units = new ArrayList<>(List.of(unit));
        for (int number = 1; number < 8; number++) {
            units.add(insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,?)", property, "ROOM_" + number));
        }
        snapshot(units);
        List<Long> postIds = new ArrayList<>();
        for (long unitId : units) {
            long id = post(unitId, 2000 + unitId, 10000, creator);
            postIds.addFirst(id);
            support.favorite(id, true, tenant);
        }
        jdbc.update("""
                UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)+INTERVAL 2 DAY
                WHERE creator_user_id=? ORDER BY id DESC LIMIT 1
                """, creator.userId());
        List<Post> expected = postIds.stream().limit(size).map(promotion::detail).toList();
        var offers = cooperationService.personalCooperations(creator, "creator", 1, size).items();
        var properties = offers.stream().map(offer -> creatorManagement.unit(creator, offer.unitId())).toList();

        Assertions.assertAll(
                () -> {
                    var content = QueryBudget.read(jdbc, transactions, 3,
                            () -> creatorManagement.content(creator, "all", "all", "", 0, 1, size));
                    assertThat(content.posts().total()).isEqualTo(8);
                    assertThat(content.counts()).containsEntry("PUBLIC", 8L);
                    assertThat(content.posts().items()).extracting(item -> item.post()).isEqualTo(expected);
                    assertThat(content.posts().items()).extracting(item -> item.property()).isEqualTo(properties);
                    assertThat(content.posts().items()).allSatisfy(item -> {
                        assertThat(item.imageSource()).isEqualTo("POST");
                        assertThat(item.favoriteCount()).isOne();
                        assertThat(item.authorizationStatus()).isEqualTo("ACTIVE");
                    });
                },
                () -> {
                    var page = QueryBudget.read(jdbc, transactions, 4,
                            () -> creatorManagement.cooperations(creator, "all", "虚构测试房源", 1, size));
                    assertThat(page.cooperations().total()).isEqualTo(8);
                    assertThat(page.counts()).containsEntry("ACTIVE", 8L).containsEntry("ended", 0L);
                    assertThat(page.expiringCount()).isOne();
                    assertThat(page.cooperations().items()).extracting(item -> item.cooperation()).isEqualTo(offers);
                    assertThat(page.cooperations().items()).extracting(item -> item.property()).isEqualTo(properties);
                    assertThat(page.cooperations().items()).allMatch(item -> item.publishable());
                },
                () -> {
                    var overview = QueryBudget.read(jdbc, transactions, 3,
                            () -> creatorWorkspace.overview(creator, "promotion", 1, size));
                    assertThat(overview.posts().total()).isEqualTo(8);
                    assertThat(overview.stats().activeCooperations()).isEqualTo(8);
                    assertThat(overview.stats().expiringCooperations()).isOne();
                    assertThat(overview.posts().items()).extracting(item -> item.post()).isEqualTo(expected);
                    assertThat(overview.posts().items()).allMatch(item -> item.favoriteCount() == 1);
                },
                () -> {
                    var favorites = QueryBudget.read(jdbc, transactions, 3, () -> support.favorites(tenant, 1, size));
                    assertThat(favorites.total()).isEqualTo(8);
                    assertThat(favorites.items()).isEqualTo(expected);
                });
    }

    /** 保留本人已隐藏的推广记录，公开概览和收藏仅显示有权展示的内容，账号兼有管理员身份也不扩大范围。 */
    @Test
    void creatorPagesScopeHiddenPostsAndPublicFavorites() {
        long first = post(unit, 2000, 0, creator);
        var card = promotion.detail(first);
        var fallback = promotion.publish(new PostInput("合作文字推广", "房源原图", List.of(), card.cooperationId()), creator);
        var normal = promotion.publish(new PostInput(
                "普通城市记录", "独立地区", List.of(), null, "浙江省", "杭州市", "上城区"), creator);
        var other = new BusinessActor(user("CREATOR").userId(), Set.of("ROLE_CREATOR", "ROLE_ADMIN"));
        long foreign = post(unit, 1000, 0, other);
        for (long id : List.of(first, fallback.id(), normal.id(), foreign)) {
            support.favorite(id, true, tenant);
        }
        support.favorite(first, true, other);
        promotion.hide(first, new Hide(card.version(), "作者主动隐藏"), creator);
        var hidden = context.getBean(CommunityPostService.class).ownDetail(first, creator);
        status(404, () -> promotion.detail(first));
        status(404, () -> context.getBean(CommunityPostService.class).ownDetail(first, other));
        var managed = creatorManagement.content(creator, "all", "all", "", 0, 1, 8);
        assertThat(managed.counts()).containsEntry("PUBLIC", 2L).containsEntry("HIDDEN", 1L);
        assertThat(managed.posts().items()).extracting(item -> item.post()).containsExactly(normal, fallback, hidden);
        assertThat(managed.posts().items()).extracting(item -> item.imageSource()).containsExactly("TEXT", "PROPERTY", "POST");
        assertThat(creatorManagement.content(other, "all", "all", "", 0, 1, 8).posts().items())
                .extracting(item -> item.post().id()).containsExactly(foreign);
        assertThat(creatorManagement.cooperations(other, "all", "", 1, 8).cooperations().total()).isOne();
        assertThat(creatorWorkspace.overview(creator, "all", 2, 1).posts().items())
                .extracting(item -> item.post()).containsExactly(fallback);
        assertThat(support.favorites(other, 1, 8).total()).isZero();
        assertThat(support.favorites(tenant, 2, 1).items()).containsExactly(normal);
        assertThat(support.favorites(tenant, 1, 8).items()).containsExactly(promotion.detail(foreign), normal, fallback);
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?", other.userId());
        var publicFavorites = QueryBudget.read(jdbc, transactions, 3, () -> support.favorites(tenant, 1, 8));
        assertThat(publicFavorites.total()).isEqualTo(2);
        assertThat(publicFavorites.items()).containsExactly(normal, fallback);
        assertThat(QueryBudget.read(jdbc, transactions, 2,
                () -> creatorManagement.content(creator, "normal", "all", "", 0, 1, 8)).posts().items())
                .extracting(item -> item.post()).containsExactly(normal);
        assertThat(QueryBudget.read(jdbc, transactions, 2,
                () -> creatorWorkspace.overview(creator, "normal", 1, 8)).posts().items())
                .extracting(item -> item.post()).containsExactly(normal);
    }

    /** 同一单元的历史和当前授权分别展示，合作分页只检索当前版本标题，切换版本后列表同步更新。 */
    @Test
    void creatorPagesTrackAuthorizationAndCurrentRevisionAcrossPages() {
        long pendingUnit = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'LATER')", property);
        snapshot(List.of(unit, pendingUnit));
        long historical = post(unit, 2000, 0, creator);
        var firstOffer = cooperationService.personalCooperations(creator, "creator", 1, 1).items().getFirst();
        promotion.revoke(firstOffer.id(), new Hide(firstOffer.version(), "终止原报价"), creator);
        long current = post(unit, 3200, 0, creator);
        var active = promotion.detail(current);
        var pending = promotion.offer(offer(pendingUnit, 2200, 0), creator);
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 DAY WHERE id=?", pending.id());
        jdbc.update("""
                INSERT INTO property_revision(property_id, revision_number, snapshot_json)
                SELECT property_id, 2, JSON_SET(snapshot_json, '$.input.title', '改版测试标题',
                        '$.units[0].monthlyRentFen', 175000, '$.units[0].name', '改版主卧')
                FROM property_revision WHERE property_id=? AND revision_number=1
                """, property);
        assertThat(creatorManagement.cooperations(creator, "all", "改版测试标题", 1, 8).cooperations().total()).isZero();
        var page = creatorManagement.cooperations(creator, "all", "虚构测试房源", 2, 1);
        assertThat(page.counts()).containsEntry("all", 3L).containsEntry("ACTIVE", 1L)
                .containsEntry("EXPIRED", 1L).containsEntry("REVOKED", 1L).containsEntry("ended", 2L);
        assertThat(page.cooperations().items()).extracting(item -> item.cooperation().id())
                .containsExactly(active.cooperationId());
        var ended = creatorManagement.cooperations(creator, "ended", "", 1, 8).cooperations();
        assertThat(ended.items()).extracting(item -> item.cooperation().id()).containsExactly(pending.id(), firstOffer.id());
        assertThat(ended.items()).allMatch(item -> !item.publishable());
        jdbc.update("UPDATE rental_property SET revision_number=2 WHERE id=?", property);
        assertThat(creatorManagement.cooperations(creator, "all", "虚构测试房源", 1, 8).cooperations().total()).isZero();
        var latest = creatorManagement.cooperations(creator, "ACTIVE", "改版测试标题", 1, 8).cooperations();
        assertThat(latest.total()).isOne();
        assertThat(latest.items().getFirst().property().unitName()).isEqualTo("改版主卧");
        var items = creatorManagement.content(creator, "promotion", "all", "", 0, 1, 8).posts().items();
        assertThat(items).extracting(item -> item.post()).containsExactly(promotion.detail(current), promotion.detail(historical));
        assertThat(items).extracting(item -> item.authorizationStatus()).containsExactly("ACTIVE", "REVOKED");
        assertThat(items).extracting(item -> item.post().cardActive()).containsExactly(true, false);
        assertThat(items).allMatch(item -> item.property().monthlyRentFen() == 175000);
    }

    /** 已出租时继续展示公开摘要并关闭推广，隐藏的房源标题不得被关键词搜索命中。 */
    @Test
    void creatorPagesRetainRentedSummaryAndRespectListingVisibility() {
        var booking = arrived(unit, tenant, 0, 10000);
        var expected = creatorManagement.unit(creator, unit);
        var intent = leases.create(booking.id(), action(booking.version()), owner);
        intent = leases.confirm(intent.id(), confirm(intent.version(), evidence(owner)), owner);
        intent = leases.confirm(intent.id(), confirm(intent.version(), evidence(tenant)), tenant);
        leases.review(intent.id(), new BookingContracts.Decision(intent.version(), true, "核实双方成交凭证"), admin);
        var offer = creatorManagement.cooperations(creator, "all", expected.title(), 1, 8).cooperations().items().getFirst();
        var content = creatorManagement.content(creator, "promotion", "all", "", 0, 1, 8).posts().items().getFirst();
        assertThat(offer.publishable()).isFalse();
        assertThat(offer.property().available()).isFalse();
        assertThat(offer.property().unavailableReason()).isEqualTo(com.enjoyrent.promotion.model.UnitUnavailableReason.RENTED);
        assertThat(offer.property()).usingRecursiveComparison()
                .ignoringFields("available", "unavailableReason").isEqualTo(expected);
        assertThat(content.property()).isEqualTo(offer.property());
        assertThat(content.post()).isEqualTo(promotion.detail(content.post().id()));
        assertThat(content.post().cardActive()).isFalse();
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?", property);
        assertThat(creatorManagement.cooperations(creator, "all", expected.title(), 1, 8).cooperations().total()).isZero();
        var placeholder = creatorManagement.cooperations(creator, "all", String.valueOf(unit), 1, 8)
                .cooperations().items().getFirst().property();
        assertThat(placeholder.unavailableReason()).isEqualTo(com.enjoyrent.promotion.model.UnitUnavailableReason.NOT_LISTED);
        assertThat(placeholder.ownerName()).isEmpty();
        assertThat(placeholder.photoFileId()).isNull();
    }

    /** 账号停用、产权关联和单元移除均会立即关闭发布入口，已保存的合作状态不随查询改变。 */
    @Test
    void creatorPagesRecheckCreatorAndCurrentRevision() {
        long promoted = post(unit, 2000, 0, creator);
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?", creator.userId());
        assertThat(creatorManagement.cooperations(creator, "ACTIVE", "", 1, 8).cooperations().items().getFirst()
                .publishable()).isFalse();
        assertThat(creatorManagement.content(creator, "all", "all", "", 0, 1, 8).posts().items().getFirst()
                .post().cardActive()).isFalse();
        jdbc.update("UPDATE app_user SET enabled=TRUE WHERE id=?", creator.userId());
        jdbc.update("INSERT INTO owner_profile(user_id, verified_owner_id) VALUES(?,?)", creator.userId(), verified);
        assertThat(creatorManagement.cooperations(creator, "ACTIVE", "", 1, 8).cooperations().items().getFirst()
                .publishable()).isFalse();
        assertThat(creatorWorkspace.overview(creator, "promotion", 1, 8).posts().items().getFirst().post().cardActive()).isFalse();
        snapshot(List.of());
        var content = creatorManagement.content(creator, "promotion", "all", "", 0, 1, 8).posts().items().getFirst();
        assertThat(content.authorizationStatus()).isEqualTo("ACTIVE");
        assertThat(content.property().unavailableReason()).isEqualTo(com.enjoyrent.promotion.model.UnitUnavailableReason.UNIT_MISSING);
        assertThat(content.post()).isEqualTo(promotion.detail(promoted));
    }

    /** 管理筛选在SQL分页前执行，普通帖、下架历史和本人图片来源均准确返回。 */
    @Test void creatorManagementContentFiltersAndImageSources() {
        long promoted = post(unit,2000,0,creator);
        var ordinary = promotion.publish(new PostInput("普通内容筛选", "本人文字记录", List.of(), null, "浙江省", "杭州", "西湖区"),creator);
        var hidden = promotion.publish(new PostInput("普通下架筛选", "下架内容仍应能管理", List.of(), null, "浙江省", "杭州", "西湖区"),creator);
        promotion.hide(hidden.id(),new Hide(0,"测试作者下架内容"),creator);
        promotion.publish(new PostInput("普通他人筛选", "不可读取其他账号内容", List.of(), null, "浙江省", "杭州", "西湖区"),tenant);
        var value=creatorManagement.content(creator,"normal","all","筛选",0,2,1);
        assertThat(value.posts().total()).isEqualTo(2);
        assertThat(value.posts().items()).hasSize(1);
        assertThat(value.posts().items().getFirst().post().id()).isEqualTo(ordinary.id());
        assertThat(value.counts()).containsEntry("PUBLIC",1L).containsEntry("HIDDEN",1L);
        assertThat(creatorManagement.content(creator,"normal","HIDDEN","",0,1,8).posts().items().getFirst().post().id()).isEqualTo(hidden.id());
        assertThat(creatorManagement.content(creator,"promotion","all","",0,1,8).posts().items().getFirst().imageSource()).isEqualTo("POST");
        long coop=promotion.detail(promoted).cooperationId();
        long fallback=promotion.publish(new PostInput("房源图片兜底", "没有上传图片", List.of(), coop),creator).id();
        long photo=publicPhoto(owner);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.input.photoFileIds',JSON_ARRAY(?)) WHERE property_id=?",photo,property);
        var item=creatorManagement.content(creator,"promotion","all","房源图片兜底",0,1,8).posts().items().getFirst();
        assertThat(item.post().id()).isEqualTo(fallback);
        assertThat(item.imageSource()).isEqualTo("PROPERTY");
        assertThat(item.post().photoFileIds()).containsExactly(photo);
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?",property);
        item=creatorManagement.content(creator,"promotion","all","房源图片兜底",0,1,8).posts().items().getFirst();
        assertThat(item.imageSource()).isEqualTo("TEXT");
        assertThat(item.property().title()).isEqualTo("房源暂不可用");
        assertThat(item.property().photoFileId()).isNull();
        status(403,()->creatorManagement.content(tenant,"all","all","",0,1,8));
        status(400,()->creatorManagement.content(creator,"all","INVALID","",0,1,8));
        status(400,()->creatorManagement.content(creator,"all","all","",999,1,8));
    }

    /** 旧合作链接只能定位本人原单元的报价，其他账号和同套房的其他房间各自独立。 */
    @Test
    void creatorUnitEntryScopesOffersToTheExactActorAndUnit() {
        var other = user("CREATOR");
        long sibling = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')", property);
        snapshot(List.of(unit, sibling));
        var initial = creatorManagement.entry(creator, unit);
        assertThat(initial.unitId()).isEqualTo(unit);
        assertThat(initial.propertyId()).isEqualTo(property);
        assertThat(initial.previouslyCooperated()).isFalse();
        assertThat(initial.current()).isNull();
        status(403, () -> creatorManagement.entry(tenant, unit));
        status(400, () -> creatorManagement.entry(creator, 0));
        status(404, () -> creatorManagement.entry(creator, Long.MAX_VALUE));
        status(400, () -> creatorManagement.entry(new BusinessActor(owner.userId(), Set.of("ROLE_CREATOR")), unit));

        var pending = promotion.offer(offer(unit, 2000, 100000), creator);
        var waiting = creatorManagement.entry(creator, unit);
        assertThat(waiting.current().cooperation()).isEqualTo(pending);
        assertThat(waiting.current().publishable()).isFalse();
        assertThat(waiting.previouslyCooperated()).isFalse();
        assertThat(creatorManagement.entry(other, unit).current()).isNull();
        assertThat(creatorManagement.entry(creator, sibling).current()).isNull();
        var accepted = promotion.decide(pending.id(), new PromotionContracts.Decision(0, true, "同意报价"), owner);
        var active = creatorManagement.entry(creator, unit);
        assertThat(active.current().cooperation()).isEqualTo(accepted);
        assertThat(active.current().publishable()).isTrue();
        assertThat(active.current()).isEqualTo(
                creatorManagement.cooperations(creator, "ACTIVE", "", 1, 8).cooperations().items().getFirst());
        assertThat(creatorManagement.entry(other, unit).previouslyCooperated()).isFalse();
        assertThat(creatorManagement.entry(creator, sibling).previouslyCooperated()).isFalse();
        promotion.revoke(accepted.id(), new Hide(accepted.version(), "结束合作后重新核对历史"), creator);
        var past = creatorManagement.entry(creator, unit);
        assertThat(past.previouslyCooperated()).isTrue();
        assertThat(past.current()).isNull();
        assertThat(past.propertyId()).isEqualTo(property);
    }

    /** 未获接受的过期报价不算历史，下架时仅保留本人的现有合作占位，不能发起新申请。 */
    @Test
    void creatorUnitEntryHidesUnavailablePropertyAndSkipsExpiredOffers() {
        var pending = promotion.offer(offer(unit, 2000, 100000), creator);
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", pending.id());
        var expired = creatorManagement.entry(creator, unit);
        assertThat(expired.current()).isNull();
        assertThat(expired.previouslyCooperated()).isFalse();
        var replacement = promotion.offer(offer(unit, 2000, 0), creator);
        promotion.decide(replacement.id(), new PromotionContracts.Decision(0, true, "接受新报价"), owner);
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?", property);
        var hidden = creatorManagement.entry(creator, unit);
        assertThat(hidden.propertyId()).isNull();
        assertThat(hidden.current().cooperation().id()).isEqualTo(replacement.id());
        assertThat(hidden.current().publishable()).isFalse();
        assertThat(hidden.current().property().title()).isEqualTo("房源暂不可用");
        assertThat(hidden.current().property().photoFileId()).isNull();
        assertThat(hidden.current().property().ownerName()).isEmpty();
        var other = user("CREATOR");
        status(409, () -> creatorManagement.entry(other, unit));
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", replacement.id());
        status(409, () -> creatorManagement.entry(creator, unit));
        jdbc.update("UPDATE rental_property SET published=TRUE WHERE id=?", property);
        var past = creatorManagement.entry(creator, unit);
        assertThat(past.current()).isNull();
        assertThat(past.previouslyCooperated()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM cooperation WHERE id=?", String.class, replacement.id()))
                .isEqualTo("ACTIVE");
    }

    /** 授权到期状态由查询计算，房源不可用时不能显示发布入口，查询不改业务表。 */
    @Test void creatorManagementCooperationsReflectExpiryAndAvailability() {
        long id=post(unit,2000,0,creator),coop=promotion.detail(id).cooperationId();
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)+INTERVAL 2 DAY WHERE id=?",coop);
        var value=creatorManagement.cooperations(creator,"expiring","",1,8);
        assertThat(value.expiringCount()).isEqualTo(1);
        assertThat(value.cooperations().items().getFirst().publishable()).isTrue();
        assertThat(value.cooperations().items().getFirst().property().title()).isEqualTo("虚构测试房源");
        assertThat(creatorManagement.unit(creator,unit).unitName()).isEqualTo("测试房间");
        status(400,()->creatorManagement.unit(new BusinessActor(owner.userId(),Set.of("ROLE_CREATOR")),unit));
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?",property);
        assertThat(creatorManagement.cooperations(creator,"ACTIVE","",1,8).cooperations().items().getFirst().publishable()).isFalse();
        status(409,()->creatorManagement.unit(creator,unit));
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",coop);
        assertThat(creatorManagement.cooperations(creator,"ended","",1,8).cooperations().items().getFirst().cooperation().status()).isEqualTo("EXPIRED");
        assertThat(creatorManagement.cooperations(creator,"ACTIVE","",1,8).cooperations().total()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM cooperation WHERE id=?",String.class,coop)).isEqualTo("ACTIVE");
    }

    /** 工作台只汇总本人公开内容与合作，类型分页和互动数不包含其他账号或隐藏帖子。 */
    @Test void creatorOverviewIsScopedAndCountsCurrentContent() {
        long promoted = post(unit, 2000, 0, creator);
        long cooperation = promotion.detail(promoted).cooperationId();
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)+INTERVAL 2 DAY WHERE id=?", cooperation);
        var ordinary = promotion.publish(new PostInput("工作台普通帖", "普通内容", List.of(), null, "浙江省", "杭州市", "西湖区"), creator);
        var hidden = promotion.publish(new PostInput("已隐藏内容", "不应计入公开总数", List.of(), null, "浙江省", "杭州市", "西湖区"), creator);
        promotion.hide(hidden.id(), new Hide(hidden.version(), "作者主动下架测试内容"), creator);
        promotion.publish(new PostInput("他人内容", "不能混入本人工作台", List.of(), null, "浙江省", "杭州市", "西湖区"), tenant);
        long pendingUnit = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'PENDING')", property);
        snapshot(List.of(unit, pendingUnit));
        promotion.offer(offer(pendingUnit, 2000, 0), creator);
        jdbc.update("INSERT INTO community_post_like(post_id,user_id) VALUES(?,?)", promoted, tenant.userId());
        jdbc.update("INSERT INTO post_favorite(post_id,user_id) VALUES(?,?)", promoted, tenant.userId());
        jdbc.update("INSERT INTO community_post_comment(post_id,author_user_id,body,request_id) VALUES(?,?,'测试评论',?)", promoted, tenant.userId(), UUID.randomUUID().toString());
        var overview = creatorWorkspace.overview(creator, "all", 1, 5);
        assertThat(overview.stats().publishedCount()).isEqualTo(2);
        assertThat(overview.stats().normalCount()).isEqualTo(1);
        assertThat(overview.stats().promotionCount()).isEqualTo(1);
        assertThat(overview.stats().activeCooperations()).isEqualTo(1);
        assertThat(overview.stats().expiringCooperations()).isEqualTo(1);
        assertThat(overview.stats().pendingOffers()).isEqualTo(1);
        assertThat(overview.posts().items()).anySatisfy(content -> {
            assertThat(content.post().id()).isEqualTo(promoted);
            assertThat(content.likeCount()).isEqualTo(1);
            assertThat(content.favoriteCount()).isEqualTo(1);
            assertThat(content.commentCount()).isEqualTo(1);
        });
        assertThat(creatorWorkspace.overview(creator, "normal", 1, 1).posts().items().getFirst().post().id()).isEqualTo(ordinary.id());
        assertThat(creatorWorkspace.overview(creator, "promotion", 1, 1).posts().total()).isEqualTo(1);
        status(403, () -> creatorWorkspace.overview(tenant, "all", 1, 5));
        status(400, () -> creatorWorkspace.overview(creator, "invalid", 1, 5));
        status(400, () -> creatorWorkspace.overview(creator, "all", 0, 5));
    }

    /** 概览收益只计算本人已结算净额，待结算和完整冲正不会被展示为可得收益。 */
    @Test void creatorOverviewNetRewardsExcludeWaitingAndReversal() {
        arrived(unit, tenant, 2000, 0);
        Reward reward = rewards.list(owner, 1, 10).items().getFirst();
        assertThat(creatorWorkspace.overview(creator, "all", 1, 5).stats().settledNetFen()).isZero();
        var waiting=creatorManagement.rewards(creator,"all","all","",1,8);
        assertThat(waiting.summary().waitingNetFen()).isEqualTo(reward.netFen());
        assertThat(waiting.summary().settledNetFen()).isZero();
        rewards.dispute(reward.id(), new Action(reward.version(), "测试异议冻结汇总不会进入钱包"), creator);
        assertThat(creatorManagement.rewards(creator,"all","DISPUTED","",1,8).summary().disputedNetFen()).isEqualTo(reward.netFen());
        rewards.review(reward.id(), new BookingContracts.Decision(rewards.ownerDetail(reward.id(), owner).version(), true, "核查奖励条件满足重新计算异议期"), admin);
        jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", reward.id());
        rewards.settle(reward.id());
        assertThat(creatorWorkspace.overview(creator, "all", 1, 5).stats().settledNetFen()).isEqualTo(reward.netFen());
        assertThat(creatorManagement.rewards(creator,"all","SETTLED","",1,8).summary().settledNetFen()).isEqualTo(reward.netFen());
        assertThat(creatorManagement.reward(creator,reward.id()).settledAt()).isNotNull();
        assertThat(wallet.searchTransactions(creator,"REWARD_"+reward.id(),1,8).items().getFirst().availableAfter()).isEqualTo(reward.netFen());
        BusinessActor other = user("CREATOR");
        assertThat(creatorWorkspace.overview(new BusinessActor(other.userId(), Set.of("ROLE_CREATOR", "ROLE_ADMIN")), "all", 1, 5).stats().settledNetFen()).isZero();
        status(404,()->creatorManagement.reward(new BusinessActor(other.userId(),Set.of("ROLE_CREATOR","ROLE_ADMIN")),reward.id()));
        var report = support.report(new com.enjoyrent.support.SupportContracts.Report("REWARD", reward.id(), "独立测试核对奖励条件后申请完整冲正", List.of(evidence(tenant))), tenant);
        support.resolve(report.id(), new com.enjoyrent.support.SupportContracts.Resolve(0, "管理员核验材料，确认本次应完整冲正"), admin);
        rewards.reverse(reward.id(), new BookingContracts.Decision(rewards.ownerDetail(reward.id(), owner).version(),
                true, "依据独立核查结论进行整笔奖励冲正"), admin);
        var reversed=creatorManagement.rewards(creator,"ARRIVAL_REWARD","REVERSED",String.valueOf(reward.bookingId()),1,8);
        assertThat(reversed.summary().settledNetFen()).isZero();
        assertThat(reversed.rewards().total()).isEqualTo(1);
        assertThat(reversed.rewards().items().getFirst().reversedAt()).isNotNull();
        assertThat(creatorManagement.rewards(creator,"all","SETTLED","",1,8).rewards().total()).isZero();
        assertThat(wallet.searchTransactions(creator,"REVERSE_"+reward.id(),1,8).items().getFirst().availableAfter()).isZero();
        assertThat(creatorWorkspace.overview(creator, "all", 1, 5).stats().settledNetFen()).isZero();
    }

    /** 以北京时间的月界选取租客完整看房日程，不受普通列表页大小限制。 */
    @Test void calendarIncludesAllTenantVisitsInShanghaiMonth() {
        var month = YearMonth.of(2027, 1);
        var start = month.atDay(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();
        var end = month.plusMonths(1).atDay(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();
        String snapshot = jdbc.queryForObject("SELECT snapshot_json FROM property_revision WHERE property_id=? AND revision_number=1",
                String.class, property);
        String statement = """
                INSERT INTO booking(unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,request_id,starts_at,property_snapshot_json)
                VALUES(?,?,?,?,?,UUID(),?,?)
                """;
        var expected = new ArrayList<Long>();
        for (int i = 0; i < 12; i++) {
            expected.add(insert(statement, unit, property, tenant.userId(), owner.userId(), verified,
                    Timestamp.from(start.plusSeconds(i * 3600L)), snapshot));
        }
        insert(statement, unit, property, tenant.userId(), owner.userId(), verified, Timestamp.from(start.minusMillis(1)), snapshot);
        insert(statement, unit, property, tenant.userId(), owner.userId(), verified, Timestamp.from(end), snapshot);
        insert(statement, unit, property, creator.userId(), owner.userId(), verified, Timestamp.from(start), snapshot);
        long paid = expected.getLast();
        jdbc.update("UPDATE booking SET status='PAID' WHERE id=?", paid);
        jdbc.update("INSERT INTO booking_payment(booking_id,status) VALUES(?,'PAID')", paid);
        var rows = QueryBudget.read(jdbc,transactions,1,()->bookings.calendar(
                new BusinessActor(tenant.userId(), Set.of("ROLE_TENANT", "ROLE_ADMIN")), month.toString()));
        assertThat(rows).extracting(Booking::id).containsExactlyElementsOf(expected);
        assertThat(rows).allSatisfy(b -> {
            assertThat(b.tenantUserId()).isEqualTo(tenant.userId());
            assertThat(b.unitName()).isEqualTo("测试房间");
            assertThat(b.depositFen()).isEqualTo(5000);
        });
        assertThat(rows.subList(0, 11)).allMatch(b -> b.address() == null && b.paymentStatus().equals("NONE"));
        assertThat(rows.getLast().address()).isEqualTo("虚构私有地址");
        assertThat(rows.getLast().paymentStatus()).isEqualTo("PAID");
    }

    /** 历史来源不重写也能按新创作者视角分页与核对权限，新旧字段都映射为同一受益人。 */
    @Test void creatorPerspectiveStillReadsLegacySource(){
        long postId=post(unit,2000,0,creator);promotion.touch(postId,tenant);Booking value=create(unit,tenant);
        String stored=jdbc.queryForObject("SELECT source_json FROM booking WHERE id=?",String.class,value.id());
        jdbc.update("UPDATE booking SET source_json=? WHERE id=?",stored.replace("\"creatorUserId\"","\"promoterUserId\""),value.id());
        assertThat(bookings.detail(value.id(),creator).source().creatorUserId()).isEqualTo(creator.userId());
        assertThat(bookings.personalList(creator,"creator",1,10).items()).extracting(Booking::id).contains(value.id());
        status(400,()->bookings.personalList(creator,"promoter",1,10));
    }

    /** 推广图片选填并回退到房源，普通文字帖必须有地区；本人上传图片仍需校验归属。 */
    @Test void postTypesEnforceImagesAndRegion(){
        Cooperation pending=promotion.offer(offer(unit,2000,0),creator);
        Cooperation active=promotion.decide(pending.id(),new PromotionContracts.Decision(0,true,"同意"),owner);
        long propertyPhoto=publicPhoto(owner);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.input.photoFileIds',JSON_ARRAY(?)) WHERE property_id=?",propertyPhoto,property);
        var withoutPhotos=promotion.publish(new PostInput("无图推广","正文",List.of(),active.id()),creator);
        assertThat(withoutPhotos.photoFileIds()).containsExactly(propertyPhoto);
        assertThat(jdbc.queryForObject("SELECT photo_ids_json FROM community_post WHERE id=?",String.class,withoutPhotos.id())).isEqualTo("[]");
        long ownPhoto=publicPhoto(creator);
        var withPhotos=promotion.publish(new PostInput("自带图片推广","正文",List.of(ownPhoto),active.id()),creator);
        assertThat(withPhotos.photoFileIds()).containsExactly(ownPhoto);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_REMOVE(snapshot_json,'$.input.photoFileIds') WHERE property_id=?",property);
        assertThat(promotion.detail(withoutPhotos.id()).photoFileIds()).isEmpty();
        status(400,()->promotion.publish(new PostInput("缺地区文字帖","正文",List.of(),null),tenant));
        long foreign=publicPhoto(owner);
        assertThatThrownBy(()->promotion.publish(new PostInput("盗用图片","正文",List.of(foreign),active.id()),creator)).isInstanceOf(ResponseStatusException.class);
        var ordinary=promotion.publish(new PostInput("文字帖","正文",List.of(),null,"浙江省","杭州市","西湖区"),tenant);
        assertThat(ordinary.province()+ordinary.city()+ordinary.district()).isEqualTo("浙江省杭州市西湖区");
        assertThat(ordinary.photoFileIds()).isEmpty();
        String username=jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",String.class,tenant.userId());
        assertThat(ordinary.authorUsername()).isEqualTo(username);
        assertThat(promotion.detail(ordinary.id()).authorUsername()).isEqualTo(username);
    }

    /** 找房分页包括借用房源图片的推广帖，并排除两处均无图、普通帖及失效授权。 */
    @Test void discoveryFiltersCurrentPromotionsBeforePagination(){
        long first=post(unit,2000,0,creator);
        long coop=promotion.detail(first).cooperationId();
        promotion.publish(new PostInput("另一篇推广","正文",List.of(publicPhoto(creator)),coop,"错误省份","错误城市","错误区县"),creator);
        promotion.publish(new PostInput("普通用户帖","正文",List.of(),null,"浙江省","杭州市","西湖区"),tenant);
        insert("INSERT INTO community_post(author_user_id,title,body,photo_ids_json,cooperation_id) VALUES(?,'历史无图推广','正文','[]',?)",creator.userId(),coop);
        long propertyPhoto=publicPhoto(owner);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.input.photoFileIds',JSON_ARRAY(?)) WHERE property_id=?",propertyPhoto,property);
        String marker="筛选"+property;
        jdbc.update("UPDATE community_post p JOIN cooperation c ON c.id=p.cooperation_id JOIN rental_unit u ON u.id=c.unit_id SET p.title=? WHERE u.property_id=?",marker,property);
        var found=discovery.find("浙江省","杭州市","西湖区",marker,"ROOM",100000L,200000L,1,1,tenant);
        assertThat(found.total()).isEqualTo(3);assertThat(found.items()).hasSize(1);
        assertThat(found.items().getFirst().photoFileIds()).containsExactly(propertyPhoto);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_REMOVE(snapshot_json,'$.input.photoFileIds') WHERE property_id=?",property);
        assertThat(discovery.find("浙江省","杭州市","西湖区",marker,"ROOM",100000L,200000L,1,1,tenant).total()).isEqualTo(2);
        assertThat(found.items().getFirst().city()).isEqualTo("杭州");
        assertThat(found.items().getFirst().authorUsername()).isEqualTo(jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",String.class,creator.userId()));
        assertThat(discovery.find("浙江省","杭州","西湖区",marker,"ROOM",null,null,2,1,tenant).items()).hasSize(1);
        assertThat(discovery.find("浙江省","杭州","滨江区",marker,"",null,null,1,12,tenant).total()).isZero();
        assertThat(discovery.find("","","",marker,"",200001L,null,1,12,tenant).items()).isEmpty();
        jdbc.update("UPDATE app_user SET enabled=FALSE WHERE id=?",creator.userId());
        assertThat(discovery.find("","","",marker,"",null,null,1,12,tenant).total()).isZero();
        jdbc.update("UPDATE app_user SET enabled=TRUE WHERE id=?",creator.userId());
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",coop);
        assertThat(discovery.find("","","",marker,"",null,null,1,12,tenant).total()).isZero();
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)+INTERVAL 1 DAY WHERE id=?",coop);
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?",property);
        assertThat(discovery.find("","","",marker,"",null,null,1,12,tenant).total()).isZero();
        jdbc.update("UPDATE rental_property SET published=TRUE WHERE id=?",property);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.units',JSON_ARRAY()) WHERE property_id=?",property);
        assertThat(discovery.find("","","",marker,"",null,null,1,12,tenant).items()).isEmpty();
    }

    /** 房间关联帖按当前单元分页，只展示公开可见内容。 */
    @Test void unitPostsPageOnlyPublicPostsForThisRoom() {
        long sibling = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')", property);
        snapshot(List.of(unit, sibling));
        long first = post(unit, 2000, 0, creator);
        var original = promotion.detail(first);
        var second = promotion.publish(new PostInput("再看这间房", "从窗边能看到花园。", List.of(),
                original.cooperationId()), creator);
        var hidden = promotion.publish(new PostInput("下架帖", "正文", List.of(), original.cooperationId()), creator);
        promotion.hide(hidden.id(), new Hide(hidden.version(), "下架"), creator);
        promotion.publish(new PostInput("附近生活", "正文", List.of(), null, "浙江省", "杭州", "西湖区"), tenant);
        long other = post(sibling, 2000, 0, creator);
        jdbc.update("UPDATE cooperation SET status='REVOKED' WHERE id=?", original.cooperationId());
        jdbc.update("UPDATE community_post SET created_at=? WHERE id IN (?,?)",
                Timestamp.from(Instant.now()), first, second.id());

        var page = discovery.unitPosts(property, unit, 1, 1);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(second.id());
            assertThat(item.coverFileId()).isEqualTo(second.photoFileIds().getFirst());
            assertThat(item.excerpt()).isEqualTo(second.body());
            assertThat(item.authorUsername()).isEqualTo(original.authorUsername());
        });
        assertThat(discovery.unitPosts(property, unit, 2, 1).items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(first);
            assertThat(item.coverFileId()).isEqualTo(original.photoFileIds().getFirst());
        });
        assertThat(discovery.unitPosts(property, sibling, 1, 6).items())
                .extracting(UnitPostSummary::id).containsExactly(other);
        status(400, () -> discovery.unitPosts(property, unit, 0, 6));
        status(404, () -> discovery.unitPosts(property, Long.MAX_VALUE, 1, 6));
        snapshot(List.of(sibling));
        status(404, () -> discovery.unitPosts(property, unit, 1, 6));
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?", property);
        status(404, () -> discovery.unitPosts(property, sibling, 1, 6));
    }

    /** 同房两个分间各自推广时，月租边界、结果计数和列表面积均落在所选单元上。 */
    @Test
    void discoveryMatchesRentAndAreaToThePromotedRoom() {
        long secondUnit = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')", property);
        snapshot(List.of(unit, secondUnit));
        jdbc.update("""
                UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,
                    '$.input.community','春江里', '$.units[1].name','南向主卧',
                    '$.units[1].area',23.75, '$.units[1].monthlyRentFen',285050)
                WHERE property_id=?
                """, property);
        long first = post(unit, 2000, 0, creator);
        long second = post(secondUnit, 2000, 0, creator);
        String keyword = "同房分间" + property;
        jdbc.update("UPDATE community_post SET title=? WHERE id IN (?,?)", keyword, first, second);
        var found = discovery.find("", "杭州市", "", keyword, "ROOM", 285050L, 285050L, 1, 12, tenant);
        assertThat(found.total()).isOne();
        assertThat(found.items()).singleElement().satisfies(item -> {
            assertThat(item.id()).isEqualTo(second);
            assertThat(item.propertyId()).isEqualTo(property);
            assertThat(item.unitId()).isEqualTo(secondUnit);
            assertThat(item.community()).isEqualTo("春江里");
            assertThat(item.unitName()).isEqualTo("南向主卧");
            assertThat(item.unitArea()).isEqualByComparingTo("23.75");
            assertThat(item.monthlyRentFen()).isEqualTo(285050L);
        });
        var cheaper = discovery.find("", "杭州", "", keyword, "ROOM", null, 285049L, 1, 12, null);
        assertThat(cheaper.items()).extracting(Post::id).containsExactly(first);
    }

    /** 帖子与房源浏览分别幂等保存，房源状态跨同房推广共享且账户互不泄漏，不生成归因。 */
    @Test void independentViewHistoryDoesNotCreateAttribution(){
        long id=post(unit,2000,0,creator),coop=promotion.detail(id).cooperationId();
        long second=promotion.publish(new PostInput("另一篇推广","正文",List.of(publicPhoto(creator)),coop),creator).id();
        discovery.viewPost(id,tenant);discovery.viewPost(id,tenant);
        assertThat(discovery.home("",1,50,tenant).items()).filteredOn(p->p.id()==id).singleElement().satisfies(p->{
            assertThat(p.authorUsername()).isEqualTo(jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",String.class,creator.userId()));
            assertThat(p.postViewed()).isTrue();
            assertThat(p.propertyViewed()).isFalse();
        });
        discovery.viewProperty(property,tenant);discovery.viewProperty(property,tenant);
        assertThat(discovery.home("",1,50,tenant).items().stream().filter(p->p.id()==second).findFirst().orElseThrow().propertyViewed()).isTrue();
        assertThat(discovery.home("",1,50,creator).items()).allMatch(p->!p.propertyViewed() && !p.postViewed());
        assertThat(discovery.home("",1,50,null).items()).allMatch(p->!p.propertyViewed() && !p.postViewed());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_post_view WHERE user_id=?",Long.class,tenant.userId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_property_view WHERE user_id=?",Long.class,tenant.userId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM promotion_touch WHERE tenant_user_id=?",Long.class,tenant.userId())).isZero();
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?",property);
        status(404,()->discovery.viewProperty(property,creator));
    }
    @Autowired BookingService bookings;
    @Autowired DepositService deposits;
    @Autowired LeaseService leases;
    @Autowired RewardService rewards;
    @Autowired WalletDemoService demo;
    @Autowired WalletQueryService wallet;
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager transactions;
    @Autowired org.springframework.context.ApplicationContext context;
    /** 同价依发布时间次序分页，阅读状态按当前访问者批量加载。 */
    @Test void discoverySortIsAppliedBeforePagingAndPreservesViewScope() {
        long other=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')",property);
        snapshot(List.of(unit,other));
        jdbc.update("""
                UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.units[1].monthlyRentFen',245099)
                WHERE property_id=?
                """,property);
        long first=post(unit,2000,0,creator), expensive=post(other,2000,0,creator);
        long latest=promotion.publish(new PostInput("同价新帖","验证同价时保持最新顺序",List.of(publicPhoto(creator)),
                promotion.detail(first).cooperationId()),creator).id();
        String marker="分间租金排序"+property;
        jdbc.update("UPDATE community_post SET title=? WHERE id IN (?,?,?)",marker,first,expensive,latest);
        discovery.viewPost(first,tenant);
        discovery.viewProperty(property,tenant);
        var asc=QueryBudget.read(jdbc,transactions,4,()->discovery.find("","","",marker,"ROOM",null,null,"rentAsc",1,2,tenant));
        assertThat(asc.total()).isEqualTo(3);
        assertThat(asc.items()).extracting(Post::id).containsExactly(latest,first);
        assertThat(asc.items()).extracting(Post::postViewed).containsExactly(false,true);
        assertThat(asc.items()).allMatch(Post::propertyViewed);
        var second=discovery.find("","","",marker,"ROOM",null,null,"rentAsc",2,2,tenant);
        assertThat(second.total()).isEqualTo(3);
        assertThat(second.items()).extracting(Post::id).containsExactly(expensive);
        var desc=QueryBudget.read(jdbc,transactions,4,()->discovery.find("","","",marker,"ROOM",null,null,"rentDesc",1,3,null));
        assertThat(desc.items()).extracting(Post::id).containsExactly(expensive,latest,first);
        assertThat(desc.items()).noneMatch(Post::postViewed).noneMatch(Post::propertyViewed);
        var empty=discovery.find("","","",marker,"ROOM",null,null,"latest",4,1,tenant);
        assertThat(empty.total()).isEqualTo(3);
        assertThat(empty.items()).isEmpty();
        assertThat(discovery.find("","","",marker,"ROOM",null,null,1,3,tenant).items())
                .extracting(Post::id).containsExactly(latest,expensive,first);
        status(400,()->discovery.find("","","",marker,"ROOM",null,null,"unsupported",1,2,tenant));
    }

    /** 分页明细与总数共用有界条件，管理队列仅比原有业务视图增加布尔回避标志。 */
    @Test void administratorReviewQueuesUseTheSameBoundedFiltersForRowsAndTotals() {
        Booking booking=arrived(unit,tenant,2000,0);
        var received=QueryBudget.read(jdbc,transactions,2,()->bookings.reviewQueue(admin,booking.id(),"ARRIVED",1,50));
        assertThat(received.total()).isOne();
        assertThat(received.items()).extracting(Booking::id).containsExactly(booking.id());
        assertThat(received.items().getFirst().reviewBlocked()).isFalse();
        assertThat(bookings.detail(booking.id(), tenant).reviewBlocked()).isNull();
        assertThat(bookings.reviewQueue(admin,booking.id(),"REVIEW",1,50).items()).isEmpty();
        status(403,()->bookings.reviewQueue(owner,booking.id(),"ARRIVED",1,50));
        status(400,()->bookings.reviewQueue(admin,0L,"ARRIVED",1,50));
        var reward=rewards.list(creator,1,20).items().getFirst();
        var waiting=QueryBudget.read(jdbc,transactions,2,()->rewards.reviewQueue(admin,reward.id(),"WAITING",1,50));
        assertThat(waiting.total()).isOne();
        assertThat(waiting.items()).containsExactly(reward);
        assertThat(rewards.reviewQueue(admin,reward.id(),"SETTLED",1,50).total()).isZero();
        status(403,()->rewards.reviewQueue(creator,reward.id(),"WAITING",1,50));

        var draft=leases.create(booking.id(),action(booking.version()),owner);
        assertThat(leases.reviewQueue(admin,draft.id(),"PENDING_REVIEW",1,50).total()).isZero();
        var one=leases.confirm(draft.id(),confirm(draft.version(),evidence(owner)),owner);
        var both=leases.confirm(draft.id(),confirm(one.version(),evidence(tenant)),tenant);
        var pending=QueryBudget.read(jdbc,transactions,2,()->leases.reviewQueue(admin,draft.id(),"PENDING_REVIEW",1,50));
        assertThat(pending.total()).isOne();
        var detail = leases.detail(both.id(),admin);
        assertThat(detail.reviewBlocked()).isNull();
        assertThat(pending.items()).containsExactly(detail.withReviewBlocked(false));
        assertThat(pending.items().getFirst().status()).isEqualTo("REVIEW");
        assertThat(leases.reviewQueue(admin,draft.id(),"PENDING_REVIEW",2,1).items()).isEmpty();
        status(403,()->leases.reviewQueue(tenant,draft.id(),"PENDING_REVIEW",1,50));
        status(400,()->leases.reviewQueue(admin,draft.id(),"UNKNOWN",1,50));
    }

    /** 合作方可提交奖励申诉，管理员切到个人页面不能读取他人申诉或交易。 */
    @Test void personalCaseAndDepositScopeIsNeverElevatedByAdminRole() throws Exception {
        Booking booking=arrived(unit,tenant,2000,0);
        Reward reward=rewards.list(creator,1,10).items().getFirst();
        var adminTenant=new BusinessActor(tenant.userId(),Set.of("ROLE_TENANT","ROLE_ADMIN"));
        assertThat(support.myDeposits(adminTenant,1,10).items()).extracting(SupportContracts.Deposit::bookingId)
                .containsExactly(booking.id());
        assertThat(support.myDeposits(owner,1,10).items()).hasSize(1);
        assertThat(support.myDeposits(admin,1,10).total()).isZero();
        assertThat(support.deposits(admin,1,10).total()).isPositive();
        var report=new SupportContracts.Report("REWARD",reward.id(),"请核对到场奖励及合作记录的归属",List.of(evidence(creator)));
        status(400,()->support.report(report,tenant));
        long unrelated=user("CREATOR").userId();
        status(404,()->support.report(report,new BusinessActor(unrelated,Set.of("ROLE_CREATOR"))));
        CountDownLatch ready=new CountDownLatch(2);
        long id;
        try(var pool=Executors.newFixedThreadPool(2)) {
            Callable<Long> submit=()->{
                ready.countDown();
                assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();
                return support.report(report,creator).id();
            };
            var first=pool.submit(submit);
            var duplicate=pool.submit(submit);
            id=first.get(10,TimeUnit.SECONDS);
            assertThat(duplicate.get(10,TimeUnit.SECONDS)).isEqualTo(id);
        }
        assertThat(support.myCases(creator,1,10).total()).isOne();
        var cases=QueryBudget.read(jdbc,transactions,2,()->support.reviewQueue(admin,id,"OPEN",1,10));
        assertThat(cases.total()).isOne();
        var personal = support.myCase(id,creator);
        assertThat(personal.reviewBlocked()).isNull();
        assertThat(cases.items()).containsExactly(personal.withReviewBlocked(false));
        status(403,()->support.reviewQueue(creator,id,"OPEN",1,10));
        assertThat(support.myCases(adminTenant,1,10).total()).isZero();
        assertThat(support.myCases(admin,1,10).total()).isZero();
        status(404,()->support.myCase(id,adminTenant));
        status(404,()->support.myCase(id,admin));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_event WHERE subject_type='CASE' AND subject_id=? AND action='REPORT'
                """,Long.class,id)).isOne();
        var decision=new SupportContracts.Resolve(0,"核对有效合作记录，到场奖励归属正确");
        status(403,()->support.resolve(id,decision,adminTenant));
        support.resolve(id,decision,admin);
        assertThat(support.reviewQueue(admin,id,"OPEN",1,10).total()).isZero();
        assertThat(support.reviewQueue(admin,id,"CLOSED",1,10).items()).extracting(SupportContracts.Case::id).containsExactly(id);
        status(409,()->support.resolve(id,decision,admin));
        assertThat(support.myCase(id,creator).resolution()).isEqualTo(decision.resolution());
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM notification WHERE user_id=? AND subject_type='CASE' AND subject_id=?
                """,Long.class,creator.userId(),id)).isOne();
        assertThat(rewards.list(creator,1,10).items().getFirst().status()).isEqualTo("WAITING");
    }

    @Autowired com.enjoyrent.support.SupportService support;
    @Autowired com.enjoyrent.catalog.service.PropertyService properties;
    @Autowired com.enjoyrent.support.UserHubService hub;
    JdbcTemplate jdbc;
    BusinessActor owner,tenant,creator,admin;
    long property,unit,verified;

    /** 本地同步通知仍只写一次，实际启用的到期补查独立关单并释放预算，保留 MQ 检查的可辨识性。 */
    @Test
    void scheduledFallbackAndSynchronousNotice() {
        Booking booking = accepted(unit, tenant, 2000, 0);
        long id = booking.id();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM booking_outbox o JOIN booking b ON b.id=o.booking_id
                WHERE o.booking_id=? AND o.accept_notice_status IS NULL AND o.accept_notice_event_id IS NULL
                  AND NOT o.sent AND o.deliver_at=b.payment_deadline
                """, Integer.class, id)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM notification n JOIN operation_event e ON e.id=n.event_id
                WHERE e.subject_type='BOOKING' AND e.subject_id=? AND e.action='ACCEPT' AND n.user_id=?
                """, Integer.class, id, tenant.userId())).isOne();
        jdbc.update("UPDATE booking SET payment_deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", id);
        try (var scheduler = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            scheduler.setParent(context);
            org.springframework.test.context.support.TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
                    scheduler, "app.booking.jobs-enabled=true", "app.booking.scan-delay-ms=250");
            scheduler.register(com.enjoyrent.booking.job.BookingJobs.class);
            scheduler.refresh();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(8))
                    .until(() -> "EXPIRED".equals(bookings.detail(id, tenant).status()));
            scheduler.getBean(com.enjoyrent.booking.job.BookingJobs.class).scan();
        }
        assertThat(wallet.summary(owner).frozenFen()).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=?
                  AND action='PAYMENT_TIMEOUT'
                """, Integer.class, id)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=?
                  AND action='MQ_TIMEOUT_CHECK'
                """, Integer.class, id)).isZero();
    }

    /** 每个测试独立构建虚构产权人与一间已审核房源。 */
    @BeforeEach void setup(){jdbc=new JdbcTemplate(source);owner=user("OWNER");tenant=user("TENANT");creator=user("CREATOR");admin=user("ADMIN");verified=insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'虚构产权人')",UUID.randomUUID().toString().replace("-","")+"0".repeat(32));jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)",owner.userId(),verified);property=insert("INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published) VALUES(?,?,'ROOM',?,'APPROVED',TRUE)",owner.userId(),verified,UUID.randomUUID().toString().replace("-","")+"0".repeat(32));unit=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_A')",property);snapshot(List.of(unit));}

    /** 推广拆分后的全部写入仍加入调用方事务，异常时合作、帖子、来源、事件和通知一起回滚。 */
    @Test
    void promotionWritesRollBackWithCallerTransaction() {
        Offer request = offer(unit, 2000, 100000);
        long photo = publicPhoto(creator);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
        assertThatThrownBy(() -> transaction.executeWithoutResult(state -> {
            Cooperation pending = promotion.offer(request, creator);
            Cooperation active = promotion.decide(pending.id(), new PromotionContracts.Decision(0, true, "接受报价"), owner);
            var post = promotion.publish(new PostInput("回滚测试推广", "测试正文", List.of(photo), active.id()), creator);
            assertThat(promotion.touch(post.id(), tenant)).isTrue();
            throw new IllegalStateException("模拟外层业务失败");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cooperation WHERE request_id=?", Long.class,
                request.requestId().toString())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM community_post WHERE author_user_id=?", Long.class,
                creator.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM promotion_touch WHERE tenant_user_id=?", Long.class,
                tenant.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_event WHERE actor_user_id IN (?,?)", Long.class,
                creator.userId(), owner.userId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE user_id IN (?,?)", Long.class,
                creator.userId(), owner.userId())).isZero();
    }

    /** 两个并发相同报价只保存一份合作及一次报价审计，房源锁继续保护幂等检查。 */
    @Test
    void concurrentPromotionOffersKeepOneRequest() throws Exception {
        Offer request = offer(unit, 2000, 100000);
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await();
                return promotion.offer(request, creator);
            });
            var second = pool.submit(() -> {
                start.await();
                return promotion.offer(request, creator);
            });
            start.countDown();
            long id = first.get(10, TimeUnit.SECONDS).id();
            assertThat(second.get(10, TimeUnit.SECONDS).id()).isEqualTo(id);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_event"
                    + " WHERE subject_type='COOPERATION' AND subject_id=? AND action='OFFER'", Long.class, id))
                    .isEqualTo(1);
        }
    }

    /** 同一事务先读后锁时必须看到另一事务已经接受的合作，不使用MyBatis第一次读取的缓存。 */
    @Test
    void cooperationIsReadAgainAfterPropertyLock() throws Exception {
        Cooperation pending = promotion.offer(offer(unit, 2000, 100000), creator);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        try (var pool = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(state -> {
                assertThat(cooperationService.require(pending.id()).getStatus()).isEqualTo("PENDING");
                var changed = pool.submit(() -> promotion.decide(pending.id(),
                        new PromotionContracts.Decision(0, true, "并发接受报价"), owner));
                try {
                    changed.get(10, TimeUnit.SECONDS);
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
                promotion.lockUnit(unit);
                assertThat(cooperationService.require(pending.id()).getStatus()).isEqualTo("ACTIVE");
                assertThat(cooperationService.require(pending.id()).getVersion()).isEqualTo(1);
            });
        }
    }

    @Autowired CooperationService cooperationService;

    /** 跨模块的锁、来源和审计入口必须由外层业务事务调用。 */
    @Test
    void promotionMandatoryBoundariesRemainEnforced() {
        assertThatThrownBy(() -> promotion.lockUnit(unit))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(() -> promotion.source(unit, tenant.userId()))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(() -> promotion.event(owner, "POST", 1, "TEST", "事务边界检查"))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(() -> promotion.systemEvent("POST", 1, "TEST", "事务边界检查"))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    /** 独立奖励分别计算服务费，整数分半入边界不会使用浮点数。 */
    @Test void feesRoundPerReward(){assertThat(BusinessRules.fee(2000)).isEqualTo(12);assertThat(BusinessRules.fee(100000)).isEqualTo(600);assertThat(BusinessRules.fee(83)).isZero();assertThat(BusinessRules.fee(84)).isEqualTo(1);}

    /** 报价幂等、权限与有效授权卡片均由后端检查。 */
    @Test void cooperationEnforcesOwnershipAndSnapshot(){Offer offer=offer(unit,2000,100000);Cooperation pending=promotion.offer(offer,creator);assertThat(promotion.offer(offer,creator).id()).isEqualTo(pending.id());status(409,()->promotion.offer(new Offer(unit,3000,100000,offer.expiresAt(),offer.requestId()),creator));status(404,()->promotion.decide(pending.id(),new PromotionContracts.Decision(0,true,"测试接受"),user("OWNER")));status(409,()->promotion.publish(new PostInput("测试推广内容","测试内容",List.of(),pending.id()),creator));Cooperation active=promotion.decide(pending.id(),new PromotionContracts.Decision(0,true,"测试接受"),owner);assertThat(active.arrivalNetFen()).isEqualTo(1988);assertThat(active.dealNetFen()).isEqualTo(99400);}

    /** 预约固定最后有效来源，后续点击及撤销不能改写已接受预约快照。 */
    @Test void lastSourceIsFrozenAndAcceptedRightsSurviveRevocation(){long first=post(unit,2000,100000,creator);BusinessActor second=user("CREATOR");long latest=post(unit,3000,20000,second);promotion.touch(first,tenant);promotion.touch(latest,tenant);Booking booking=create(unit,tenant);assertThat(booking.source().creatorUserId()).isEqualTo(second.userId());promotion.touch(first,tenant);demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);booking=bookings.accept(booking.id(),action(booking.version()),owner);long cooperation=booking.source().cooperationId();promotion.revoke(cooperation,new Hide(1,"停止新推广"),second);assertThat(bookings.detail(booking.id(),tenant).source().creatorUserId()).isEqualTo(second.userId());assertThat(wallet.summary(owner).frozenFen()).isEqualTo(3000);}

    /** 超过60天的来源和自我点击不形成新预约奖励。 */
    @Test void oldAndSelfSourcesDoNotCount(){long post=post(unit,2000,0,creator);assertThat(promotion.touch(post,creator)).isFalse();assertThat(promotion.touch(post,owner)).isFalse();promotion.touch(post,tenant);jdbc.update("UPDATE promotion_touch SET created_at=UTC_TIMESTAMP(3)-INTERVAL 61 DAY");assertThat(create(unit,tenant).source()).isNull();}

    /** 已撤销来源在接受前重检，资金不足时状态、预算及发件箱整笔回滚。 */
    @Test void acceptingRechecksAuthorizationAndRollsBackInsufficientFunds(){long post=post(unit,2000,0,creator);promotion.touch(post,tenant);Booking booking=create(unit,tenant);status(409,()->bookings.accept(booking.id(),action(0),owner));assertThat(bookings.detail(booking.id(),owner).status()).isEqualTo("REQUESTED");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_outbox WHERE booking_id=?",Long.class,booking.id())).isZero();Cooperation c=promotion.mine(creator,1,10).items().getFirst();promotion.revoke(c.id(),new Hide(c.version(),"取消授权"),creator);demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);status(409,()->bookings.accept(booking.id(),action(0),owner));assertThat(wallet.summary(owner).frozenFen()).isZero();}

    /** 并发预约接受在同一余额上竞争，不会超额冻结或产生半笔状态。 */
    @Test void concurrentAcceptanceCannotOverspend() throws Exception {long post=post(unit,8000,0,creator);BusinessActor other=user("TENANT");promotion.touch(post,tenant);promotion.touch(post,other);Booking one=create(unit,tenant),two=create(unit,other);demo.topUp(new TopUp("SMALL",UUID.randomUUID()),owner);CountDownLatch start=new CountDownLatch(1);try(var pool=Executors.newFixedThreadPool(2)){Future<Integer> a=pool.submit(()->acceptAfter(start,one.id()));Future<Integer> b=pool.submit(()->acceptAfter(start,two.id()));start.countDown();assertThat(List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);}assertThat(wallet.summary(owner).availableFen()).isEqualTo(2000);assertThat(wallet.summary(owner).frozenFen()).isEqualTo(8000);assertThat(wallet.reconcile(owner.userId(),admin).consistent()).isTrue();}

    /** 重复付款不重复记账，已付款遇到超时消息保留预算，未付款超时仅释放一次。 */
    @Test void payAndTimeoutAreIdempotent(){Booking paid=accepted(unit,tenant,2000,0);bookings.pay(paid.id(),tenant);bookings.pay(paid.id(),tenant);jdbc.update("UPDATE booking SET payment_deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",paid.id());assertThat(bookings.timeout(paid.id())).isTrue();assertThat(bookings.detail(paid.id(),tenant).status()).isEqualTo("PAID");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=?",Long.class,paid.id())).isEqualTo(1);BusinessActor other=user("TENANT");long post=promotion.browse("",1,10).items().getFirst().id();promotion.touch(post,other);Booking unpaid=create(unit,other);unpaid=bookings.accept(unpaid.id(),action(0),owner);jdbc.update("UPDATE booking SET payment_deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",unpaid.id());bookings.timeout(unpaid.id());bookings.timeout(unpaid.id());assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);}

    /** 核验和结算重复请求不重复奖励，同租客同产权人跨房间只生成一次到场奖励。 */
    @Test void attendanceDeduplicatesAcrossRoomsAndSettlesBalanced(){Booking first=arrived(unit,tenant,2000,0);long secondUnit=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')",property);snapshot(List.of(unit,secondUnit));long p=post(secondUnit,2000,0,creator);promotion.touch(p,tenant);Booking second=create(secondUnit,tenant);second=bookings.accept(second.id(),action(0),owner);second=arrive(second,tenant);assertThat(rewards.list(owner,1,10).items()).hasSize(1);assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);Reward reward=rewards.list(owner,1,10).items().getFirst();jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",reward.id());rewards.settle(reward.id());rewards.settle(reward.id());assertThat(wallet.summary(creator).availableFen()).isEqualTo(1988);assertThat(wallet.summary(owner).frozenFen()).isZero();assertThat(wallet.reconcile(owner.userId(),admin).consistent()).isTrue();assertThat(first.status()).isEqualTo("ARRIVED");assertThat(second.status()).isEqualTo("ARRIVED");}

    /** 创建另一登录账号，模拟同一实名产权人被授予审核身份。 */
    private BusinessActor relatedReviewer() {
        var related = user("ADMIN");
        jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)", related.userId(), verified);
        jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER')", related.userId());
        return new BusinessActor(related.userId(), Set.of("ROLE_ADMIN", "ROLE_OWNER"));
    }

    /** 管理员队列批量核对四种工单，不因同组出现普通帖、自然预约或其他人的申诉而串用回避条件。 */
    @Test void reviewFlagsUseTheCurrentReviewerAndTheExactSubjectOnEachRow() {
        long existing = jdbc.queryForObject("SELECT COUNT(*) FROM support_case WHERE status='OPEN'", Long.class);
        var related = relatedReviewer();
        var booking = arrived(unit, tenant, 2000, 10000);
        var natural = create(unit, user("TENANT"));
        assertThat(natural.source()).isNull();
        var intent = leases.create(booking.id(), action(booking.version()), owner);
        var reward = rewards.list(creator, 1, 10).items().getFirst();
        var ordinary = promotion.publish(new PostInput("普通内容回避", "只属于作者", List.of(), null,
                "浙江省", "杭州", "西湖区"), creator);
        var promotedReport = support.report(new SupportContracts.Report("POST", booking.source().postId(),
                "请核对本次推广内容中的授权信息", List.of()), tenant);
        var bookingReport = support.report(new SupportContracts.Report("BOOKING", booking.id(),
                "请核对这笔预约的原始到场证据", List.of()), tenant);
        var intentReport = support.report(new SupportContracts.Report("INTENT", intent.id(),
                "请核对此次意向的凭证和授权", List.of()), tenant);
        var rewardReport = support.report(new SupportContracts.Report("REWARD", reward.id(),
                "请核对本次推广对应的到场奖励", List.of()), tenant);
        var ordinaryReport = support.report(new SupportContracts.Report("POST", ordinary.id(),
                "请核对本篇普通帖中的房屋描述", List.of()), tenant);
        var relatedCases = QueryBudget.read(jdbc, transactions, 2, () -> support.reviewQueue(related, null, "OPEN", 1, 5));
        assertThat(relatedCases.total()).isEqualTo(existing + 5);
        assertThat(relatedCases.items()).containsExactly(ordinaryReport.withReviewBlocked(false),
                rewardReport.withReviewBlocked(true), intentReport.withReviewBlocked(true),
                bookingReport.withReviewBlocked(true), promotedReport.withReviewBlocked(true));
        assertThat(support.reviewQueue(related, null, "OPEN", 2, 2).items())
                .containsExactly(intentReport.withReviewBlocked(true), bookingReport.withReviewBlocked(true));
        var creatorAdmin = new BusinessActor(creator.userId(), Set.of("ROLE_ADMIN", "ROLE_CREATOR"));
        var tenantAdmin = new BusinessActor(tenant.userId(), Set.of("ROLE_ADMIN", "ROLE_TENANT"));
        var ownerAdmin = new BusinessActor(owner.userId(), Set.of("ROLE_ADMIN", "ROLE_OWNER"));
        assertThat(bookings.reviewQueue(creatorAdmin, natural.id(), null, 1, 10).items().getFirst().reviewBlocked()).isFalse();
        assertThat(bookings.reviewQueue(related, natural.id(), null, 1, 10).items().getFirst().reviewBlocked()).isTrue();
        for (var participant : List.of(creatorAdmin, tenantAdmin, ownerAdmin, related)) {
            assertThat(bookings.reviewQueue(participant, booking.id(), null, 1, 10).items().getFirst().reviewBlocked()).isTrue();
            assertThat(leases.reviewQueue(participant, intent.id(), null, 1, 10).items().getFirst().reviewBlocked()).isTrue();
            var queue = support.reviewQueue(participant, null, "OPEN", 1, 5);
            assertThat(queue.items()).extracting(SupportContracts.Case::reviewBlocked)
                    .containsExactly(participant == creatorAdmin || participant == tenantAdmin, true, true, true, true);
        }
        assertThat(support.reviewQueue(admin, null, "OPEN", 1, 5).items()).extracting(SupportContracts.Case::reviewBlocked)
                .containsExactly(false, false, false, false, false);
        assertThat(bookings.personalList(tenantAdmin, "tenant", 1, 10).items().getFirst().reviewBlocked()).isNull();
        assertThat(leases.personalList(ownerAdmin, "owner", 1, 10).items().getFirst().reviewBlocked()).isNull();
        assertThat(support.myCases(tenantAdmin, 1, 5).items()).allSatisfy(item -> assertThat(item.reviewBlocked()).isNull());
    }

    /** 已通过另一账号登记的产权人不参与预约款去向裁定，独立管理员仍能正常审核。 */
    @Test void sameOwnerCannotDecideBookingOrReceiveItsCompensation() {
        var related = relatedReviewer();
        var accepted = accepted(unit, tenant, 2000, 0);
        var paid = bookings.pay(accepted.id(), tenant);
        jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3)-INTERVAL 2 HOUR WHERE id=?", paid.id());
        var disputed = bookings.explain(paid.id(), action(paid.version()), owner);
        jdbc.update("UPDATE booking SET no_show_reported_at=UTC_TIMESTAMP(3)-INTERVAL 49 HOUR WHERE id=?", paid.id());
        var review = new Review(disputed.version(), "NO_SHOW", "已核实独立材料和完整申诉说明期", List.of(evidence(related)));
        status(403, () -> bookings.review(paid.id(), review, related));
        assertThat(bookings.detail(paid.id(), tenant).paymentStatus()).isEqualTo("PAID");
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);
        assertThat(support.myDeposits(tenant, 1, 10).items()).hasSize(1);
        var refund = new Review(disputed.version(), "REFUND", "经独立复核按双方约定全额退款");
        assertThat(bookings.review(paid.id(), refund, admin).paymentStatus()).isEqualTo("REFUNDED");
    }

    /** 成交和解约均需回避同产权账号。已发生成交奖励的原预约不得再次冻结同一项预算。 */
    @Test void sameOwnerCannotReviewOrTerminateAndEndedDealDoesNotReserveTwice() {
        var related = relatedReviewer();
        var booking = arrived(unit, tenant, 2000, 100000);
        var draft = leases.create(booking.id(), action(booking.version()), owner);
        var one = leases.confirm(draft.id(), confirm(draft.version(), evidence(owner)), owner);
        var both = leases.confirm(draft.id(), confirm(one.version(), evidence(tenant)), tenant);
        var decision = new BookingContracts.Decision(both.version(), true, "双方凭证签约及首租均核对一致");
        status(403, () -> leases.review(draft.id(), decision, related));
        assertThat(bookings.detail(booking.id(), tenant).paymentStatus()).isEqualTo("PAID");
        assertThat(rewards.list(owner, 1, 10).total()).isOne();
        var active = leases.review(draft.id(), decision, admin);
        assertThat(leases.create(booking.id(), action(booking.version()), owner).id()).isEqualTo(active.id());
        status(403, () -> leases.end(active.id(), action(active.version()), related));
        assertThat(leases.end(active.id(), action(active.version()), admin).status()).isEqualTo("ENDED");
        var balance = wallet.summary(owner);
        long transactionsBefore = wallet.transactions(owner, 1, 10).total();
        status(409, () -> leases.create(booking.id(), action(booking.version()), owner));
        assertThat(wallet.summary(owner)).isEqualTo(balance);
        assertThat(wallet.transactions(owner, 1, 10).total()).isEqualTo(transactionsBefore);
        assertThat(leases.personalList(owner, "owner", 1, 10).total()).isOne();
        assertThat(rewards.list(owner, 1, 10).total()).isEqualTo(2);
        var next = create(unit, tenant);
        var accepted = bookings.accept(next.id(), action(next.version()), owner);
        var latest = arrive(accepted, tenant);
        status(409, () -> leases.create(booking.id(), action(booking.version()), owner));
        assertThat(leases.personalList(owner, "owner", 1, 10).total()).isOne();
        demo.topUp(new TopUp("LARGE", UUID.randomUUID()), owner);
        assertThat(leases.create(booking.id(), action(booking.version()), owner).bookingId()).isEqualTo(latest.id());
    }

    /** 同一产权人的另一账号不得审核推广帖、交易或奖励相关申诉，也不能先结案再冲正。 */
    @Test void sameOwnerCannotResolveRelatedCasesReviewOrReverseRewards() {
        var related = relatedReviewer();
        var booking = arrived(unit, tenant, 2000, 10000);
        var intent = leases.create(booking.id(), action(booking.version()), owner);
        var reward = rewards.list(creator, 1, 10).items().getFirst();
        var subjects = Map.of("POST", booking.source().postId(), "BOOKING", booking.id(),
                "INTENT", intent.id(), "REWARD", reward.id());
        var decision = new SupportContracts.Resolve(0, "独立审核已完成，核对证据与原始推广来源");
        for (var subject : subjects.entrySet()) {
            var report = support.report(new SupportContracts.Report(subject.getKey(), subject.getValue(),
                    "申请独立核查本次业务和凭证", List.of(evidence(tenant))), tenant);
            status(403, () -> support.resolve(report.id(), decision, related));
            assertThat(support.myCase(report.id(), tenant).status()).isEqualTo("OPEN");
            support.resolve(report.id(), decision, admin);
        }
        rewards.dispute(reward.id(), new Action(reward.version(), "原租客申请独立核对到场事实"), tenant);
        status(403, () -> rewards.review(reward.id(), new BookingContracts.Decision(rewards.ownerDetail(reward.id(), owner).version(), false, "产权关联人员不能自行解除预留"), related));
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(12000);
        rewards.review(reward.id(), new BookingContracts.Decision(rewards.ownerDetail(reward.id(), owner).version(), true, "复核后确认达到独立奖励条件"), admin);
        jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", reward.id());
        rewards.settle(reward.id());
        var settled = wallet.summary(owner);
        long settledVersion = rewards.ownerDetail(reward.id(), owner).version();
        status(403, () -> rewards.reverse(reward.id(), new BookingContracts.Decision(settledVersion,
                true, "产权关联人员不能自行冲正奖励"), related));
        assertThat(wallet.summary(owner)).isEqualTo(settled);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_event WHERE actor_user_id=?",
                Long.class, related.userId())).isZero();
        rewards.reverse(reward.id(), new BookingContracts.Decision(settledVersion,
                true, "独立管理员执行已结案的奖励冲正"), admin);
        assertThat(wallet.reconcile(owner.userId(), admin).consistent()).isTrue();
    }

    /** 只有到期前的意向可申请冻结，补查间隙不能把已逾期的草稿无限延期。 */
    @Test void expiredDraftCannotFreezeDealBeforeTheDeadlineWorkerRuns() {
        var booking = arrived(unit, tenant, 2000, 100000);
        var draft = leases.create(booking.id(), action(booking.version()), owner);
        jdbc.update("UPDATE lease_intent SET deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", draft.id());
        status(409, () -> leases.dispute(draft.id(), action(draft.version()), tenant));
        leases.expire(draft.id());
        assertThat(leases.detail(draft.id(), owner).status()).isEqualTo("EXPIRED");
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);
    }

    /** 同一奖励重新进入异议或被到场核查冻结后，旧窗口的裁定不能释放新一轮预留。 */
    @Test void staleRewardReviewCannotDecideANewDispute() {
        var visit = arrived(unit, tenant, 2000, 0);
        var reward = rewards.list(creator, 1, 1).items().getFirst();
        var related = relatedReviewer();
        var tenantAdmin = new BusinessActor(tenant.userId(), Set.of("ROLE_ADMIN", "ROLE_TENANT"));
        assertThat(rewards.reviewQueue(related, reward.id(), null, 1, 1).items().getFirst().reviewBlocked()).isTrue();
        assertThat(rewards.reviewQueue(tenantAdmin, reward.id(), null, 1, 1).items().getFirst().reviewBlocked()).isTrue();
        status(404, () -> rewards.forTenant(visit.id(), related));
        status(404, () -> rewards.forTenant(visit.id(), owner));
        status(404, () -> rewards.forTenant(visit.id(), creator));
        var original = rewards.forTenant(visit.id(), tenantAdmin).getFirst();
        var request = new Action(original.version(), "本人核实奖励归属记录");
        rewards.dispute(original.id(), request, tenant);
        var frozen = rewards.ownerDetail(original.id(), owner);
        assertThat(frozen.version()).isGreaterThan(original.version());
        rewards.dispute(original.id(), request, tenant);
        assertThat(rewards.ownerDetail(original.id(), owner)).isEqualTo(frozen);
        rewards.review(original.id(), new BookingContracts.Decision(frozen.version(), true, "复核无误后重新开启异议期"), admin);
        var reset = rewards.ownerDetail(original.id(), owner);
        assertThat(reset.version()).isGreaterThan(frozen.version());
        status(409, () -> rewards.dispute(original.id(), request, tenant));
        rewards.dispute(original.id(), new Action(reset.version(), "第二次核验现场记录"), owner);
        var second = rewards.ownerDetail(original.id(), owner);
        var stale = new BookingContracts.Decision(frozen.version(), false, "过期页面不得拒绝新一轮奖励");
        status(409, () -> rewards.review(original.id(), stale, admin));
        assertThat(rewards.ownerDetail(original.id(), owner)).isEqualTo(second);
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);
        rewards.review(original.id(), new BookingContracts.Decision(second.version(), true, "再次复核后重新开启异议期"), admin);
        var reopened = rewards.ownerDetail(original.id(), owner);
        bookings.explain(visit.id(), action(visit.version()), tenant);
        var automatic = rewards.ownerDetail(original.id(), owner);
        assertThat(automatic.version()).isGreaterThan(reopened.version());
        assertThat(automatic.status()).isEqualTo("DISPUTED");
        status(409, () -> rewards.review(original.id(), stale, admin));
        assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);
    }

    /** 组合奖励完整独立预留，已退款的50元在后续成交不能再次抵租。 */
    @Test void independentDealRewardAndRefundRemainMutuallyExclusive(){Booking booking=arrived(unit,tenant,2000,100000);booking=bookings.notRenting(booking.id(),action(booking.version()),tenant);Intent intent=leases.create(booking.id(),action(booking.version()),owner);assertThat(wallet.summary(owner).frozenFen()).isEqualTo(102000);intent=leases.confirm(intent.id(),confirm(intent.version(),evidence(owner)),owner);intent=leases.confirm(intent.id(),confirm(intent.version(),evidence(tenant)),tenant);assertThat(intent.status()).isEqualTo("REVIEW");long intentId=intent.id();status(403,()->leases.review(intentId,new BookingContracts.Decision(2,true,"自己不能审核自己的成交资料"),new BusinessActor(owner.userId(),Set.of("ROLE_ADMIN"))));Intent active=leases.review(intent.id(),new BookingContracts.Decision(intent.version(),true,"核实签约与首租凭证符合要求"),admin);assertThat(active.status()).isEqualTo("ACTIVE");assertThat(bookings.detail(booking.id(),tenant).paymentStatus()).isEqualTo("REFUNDED");assertThat(rewards.list(owner,1,10).items()).extracting(Reward::grossFen).containsExactlyInAnyOrder(2000L,100000L);jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE owner_user_id=?",owner.userId());for(Reward reward:rewards.list(owner,1,10).items())rewards.settle(reward.id());assertThat(wallet.summary(creator).availableFen()).isEqualTo(101388);assertThat(wallet.reconcile(owner.userId(),admin).consistent()).isTrue();}

    /** 最新自然到场优先，不能继承较早预约来源；意向到期释放完整成交预留。 */
    @Test void latestNaturalArrivalDoesNotInheritOldSource(){Booking first=arrived(unit,tenant,2000,100000);Cooperation c=promotion.mine(creator,1,10).items().getFirst();promotion.revoke(c.id(),new Hide(c.version(),"停止授权"),creator);Booking natural=create(unit,tenant);natural=bookings.accept(natural.id(),action(0),owner);natural=arrive(natural,tenant);Intent intent=leases.create(first.id(),action(bookings.detail(first.id(),owner).version()),owner);assertThat(intent.bookingId()).isEqualTo(natural.id());assertThat(intent.source()).isNull();assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);}

    /** 超时只关闭待签约意向，争议中的资金不会被24小时补查释放。 */
    @Test void intentDeadlineAndDisputeKeepCorrectFunds(){Booking booking=arrived(unit,tenant,2000,100000);Intent intent=leases.create(booking.id(),action(booking.version()),owner);jdbc.update("UPDATE lease_intent SET deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",intent.id());leases.expire(intent.id());assertThat(leases.detail(intent.id(),owner).status()).isEqualTo("EXPIRED");assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);Intent next=leases.create(booking.id(),action(booking.version()),owner);leases.dispute(next.id(),action(next.version()),tenant);jdbc.update("UPDATE lease_intent SET deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",next.id());leases.expire(next.id());assertThat(leases.detail(next.id(),owner).status()).isEqualTo("DISPUTED");assertThat(wallet.summary(owner).frozenFen()).isEqualTo(102000);}

    /** 临近取消和无核验只进入人工核查，不会自动补偿房东或解除冻结。 */
    @Test void lateCancellationCannotAutomaticallyForfeitDeposit(){Booking booking=accepted(unit,tenant,2000,0);booking=bookings.pay(booking.id(),tenant);Booking paid=booking;jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3)+INTERVAL 1 HOUR WHERE id=?",paid.id());Booking review=bookings.cancel(paid.id(),action(paid.version()),tenant);assertThat(review.status()).isEqualTo("REVIEW");assertThat(review.paymentStatus()).isEqualTo("PAID");status(409,()->bookings.review(review.id(),new Review(review.version(),"NO_SHOW","须保留说明时间且有独立证据"),admin));assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);}

    /** 争议中的奖励跨过异议期也不自动结算，拒绝后仅释放原完整预留。 */
    @Test void disputedRewardRemainsFrozen(){Booking booking=arrived(unit,tenant,2000,0);Reward reward=rewards.list(owner,1,10).items().getFirst();rewards.dispute(reward.id(), new Action(reward.version(), "租客提出有待核查的有效异议"), tenant);jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",reward.id());rewards.settle(reward.id());assertThat(wallet.summary(owner).frozenFen()).isEqualTo(2000);assertThat(wallet.summary(creator).availableFen()).isZero();rewards.review(reward.id(), new BookingContracts.Decision(rewards.ownerDetail(reward.id(), owner).version(), false, "管理员核查本次到场不满足奖励条件"), admin);assertThat(wallet.summary(owner).frozenFen()).isZero();assertThat(bookings.detail(booking.id(),tenant).status()).isEqualTo("ARRIVED");}

    /** 已结算奖励只能在独立申诉核查后新增冲正，原流水及原结算状态仍完整保留。 */
    @Test
    void reversalAppendsBalancedEntriesAndIsIdempotent() {
        arrived(unit, tenant, 2000, 0);
        Reward reward = rewards.list(owner, 1, 10).items().getFirst();
        jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", reward.id());
        rewards.settle(reward.id());
        long version = rewards.ownerDetail(reward.id(), owner).version();
        assertThat(version).isGreaterThan(reward.version());
        status(409, () -> rewards.reverse(reward.id(), new BookingContracts.Decision(version, true,
                "没有核查结论不能直接回滚已结算奖励"), admin));
        var report = support.report(new SupportContracts.Report("REWARD", reward.id(),
                "双方提交材料发现本次奖励条件不成立", List.of(evidence(tenant))), tenant);
        support.resolve(report.id(), new SupportContracts.Resolve(0, "管理员独立核查凭证，确认应整笔冲正"), admin);
        status(409, () -> rewards.reverse(reward.id(), new BookingContracts.Decision(reward.version(), true,
                "旧结算状态不能用于执行整笔冲正"), admin));
        status(400, () -> rewards.reverse(reward.id(), new BookingContracts.Decision(version, false,
                "没有明确同意时保留原账本"), admin));
        assertThat(wallet.summary(creator).availableFen()).isEqualTo(1988);
        assertThat(wallet.transactions(creator, 1, 10).items()).hasSize(1);
        rewards.reverse(reward.id(), new BookingContracts.Decision(version, true, "核查结案后进行整笔独立冲正"), admin);
        rewards.reverse(reward.id(), new BookingContracts.Decision(version, true, "重复冲正不得再记账或覆盖原决定"), admin);
        assertThat(wallet.summary(creator).availableFen()).isZero();
        assertThat(wallet.summary(owner).availableFen()).isEqualTo(150000);
        assertThat(wallet.reconcile(owner.userId(),admin).consistent()).isTrue();
        assertThat(rewards.list(owner, 1, 10).items().getFirst().reversed()).isTrue();
        assertThat(wallet.transactions(creator, 1, 10).items()).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT reason FROM reward_reversal WHERE reward_id=?",
                String.class, reward.id())).isEqualTo("核查结案后进行整笔独立冲正");
    }

    /** 未退款预约款在成交时只能抵租一次，退款补查和成交审批并发也不会产生双重去向。 */
    @Test void refundAndRentCreditAreExclusiveUnderConcurrency() throws Exception {Booking booking=arrived(unit,tenant,0,10000);Intent intent=leases.create(booking.id(),action(booking.version()),owner);intent=leases.confirm(intent.id(),confirm(intent.version(),evidence(owner)),owner);intent=leases.confirm(intent.id(),confirm(intent.version(),evidence(tenant)),tenant);long intentId=intent.id(),version=intent.version();jdbc.update("UPDATE booking SET arrived_at=UTC_TIMESTAMP(3)-INTERVAL 8 DAY WHERE id=?",booking.id());CountDownLatch start=new CountDownLatch(1);try(var pool=Executors.newFixedThreadPool(2)){var a=pool.submit(()->{start.await();bookings.refundDue(booking.id());return true;});var b=pool.submit(()->{start.await();leases.review(intentId,new BookingContracts.Decision(version,true,"签约与线下首租支付凭证核查通过"),admin);return true;});start.countDown();a.get(10,TimeUnit.SECONDS);b.get(10,TimeUnit.SECONDS);}assertThat(bookings.detail(booking.id(),tenant).paymentStatus()).isIn("REFUNDED","RENT_CREDIT");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=? AND kind IN ('REFUND','RENT_CREDIT')",Long.class,booking.id())).isEqualTo(1);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_entry e JOIN deposit_transaction t ON t.id=e.transaction_id WHERE t.booking_id=?",Long.class,booking.id())).isEqualTo(2);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_transaction t LEFT JOIN deposit_entry e ON e.transaction_id=t.id AND e.kind=t.kind WHERE t.booking_id=? AND (e.id IS NULL OR e.amount_fen<>t.amount_fen)",Long.class,booking.id())).isZero();}

    /** 四种业务都生成单条、正数金额、真实参与者对应的资金流向，重复请求不重复记账。 */
    @Test void depositMovementsUseSingleTransferAndUserIds(){
        for(String disposition:List.of("REFUNDED","RENT_CREDIT","COMPENSATED")){
            BusinessActor payer=user("TENANT");Booking booking=create(unit,payer);
            booking=bookings.accept(booking.id(),action(booking.version()),owner);
            bookings.pay(booking.id(),payer);bookings.pay(booking.id(),payer);
            long bookingId=booking.id();
            new TransactionTemplate(transactions).executeWithoutResult(state->{bookings.locked(bookingId);deposits.dispose(bookingId,disposition,"独立资金去向测试");deposits.dispose(bookingId,disposition,"重复请求");});
            var rows=jdbc.queryForList("SELECT e.* FROM deposit_entry e JOIN deposit_transaction t ON t.id=e.transaction_id WHERE t.booking_id=? ORDER BY e.id",bookingId);
            assertThat(rows).hasSize(2);
            assertThat(rows.getFirst()).containsEntry("from_id",Long.toString(payer.userId())).containsEntry("to_id",DepositService.PLATFORM_ESCROW).containsEntry("kind","PAY").containsEntry("amount_fen",5000L);
            String kind=switch(disposition){case "REFUNDED"->"REFUND";case "RENT_CREDIT"->"RENT_CREDIT";default->"COMPENSATE";};
            String recipient=Long.toString(disposition.equals("REFUNDED")?payer.userId():owner.userId());
            assertThat(rows.getLast()).containsEntry("from_id",DepositService.PLATFORM_ESCROW).containsEntry("to_id",recipient).containsEntry("kind",kind).containsEntry("amount_fen",5000L);
            String different=disposition.equals("REFUNDED")?"RENT_CREDIT":"REFUNDED";
            status(409,()->new TransactionTemplate(transactions).executeWithoutResult(state->{bookings.locked(bookingId);deposits.dispose(bookingId,different,"拒绝重复处置");}));
        }
    }

    /** 数据库拒绝非法枚举、资金方向、金额、父子类型不一致和重复资金流向。 */
    @Test void depositTransferConstraintsRejectInvalidWrites(){
        Booking booking=create(unit,tenant);
        assertThatThrownBy(()->insert("INSERT INTO deposit_transaction(booking_id,kind,operation_key,reason) VALUES(?,'UNKNOWN',?,'测试')",booking.id(),UUID.randomUUID().toString())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        long transaction=insert("INSERT INTO deposit_transaction(booking_id,kind,operation_key,reason) VALUES(?,'REFUND',?,'测试')",booking.id(),UUID.randomUUID().toString());
        String sql="INSERT INTO deposit_entry(transaction_id,from_id,to_id,kind,amount_fen) VALUES(?,?,?,?,?)";
        String payer=Long.toString(tenant.userId());
        assertThatThrownBy(()->jdbc.update(sql,transaction,payer,DepositService.PLATFORM_ESCROW,"REFUND",5000)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update(sql,transaction,DepositService.PLATFORM_ESCROW,payer,"COMPENSATE",5000)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update(sql,transaction,DepositService.PLATFORM_ESCROW,"unknown-user","REFUND",5000)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update(sql,transaction,DepositService.PLATFORM_ESCROW,payer,"REFUND",0)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update(sql,transaction,DepositService.PLATFORM_ESCROW,payer,"UNKNOWN",5000)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        jdbc.update(sql,transaction,DepositService.PLATFORM_ESCROW,payer,"REFUND",5000);
        assertThatThrownBy(()->jdbc.update(sql,transaction,DepositService.PLATFORM_ESCROW,payer,"REFUND",5000)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update("UPDATE deposit_entry SET amount_fen=5000 WHERE transaction_id=?",transaction)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update("DELETE FROM deposit_transaction WHERE id=?",transaction)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT DATA_TYPE FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='deposit_entry' AND column_name='kind'",String.class)).isEqualTo("enum");
    }

    /** 外层业务回滚时，付款状态、流水和资金流向必须一起撤销。 */
    @Test void depositTransferRollsBackWithPayment(){
        Booking booking=create(unit,tenant);
        assertThatThrownBy(()->new TransactionTemplate(transactions).executeWithoutResult(state->{bookings.locked(booking.id());deposits.pay(booking.id());throw new IllegalStateException("模拟后续业务失败");})).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking_payment WHERE booking_id=?",Long.class,booking.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=?",Long.class,booking.id())).isZero();
    }

    /** 成交凭证只能由上传者引用，对方不能读取本人之外的私有凭证ID。 */
    @Test void evidenceOwnershipAndPrivateViewsAreEnforced(){Booking booking=arrived(unit,tenant,2000,100000);Intent intent=leases.create(booking.id(),action(booking.version()),owner);long ownerFile=evidence(owner);status(400,()->leases.confirm(intent.id(),confirm(0,ownerFile),tenant));leases.confirm(intent.id(),confirm(0,ownerFile),owner);assertThat(leases.detail(intent.id(),tenant).ownerEvidence()).isEmpty();assertThat(leases.detail(intent.id(),admin).ownerEvidence()).containsExactly(ownerFile);status(404,()->leases.detail(intent.id(),creator));}

    /** 文字咨询按业务上下文推导接收人并幂等发送，第三人不能读取消息。 */
    @Test void conversationsAndNotificationsArePrivate(){var conversation=support.contact(new com.enjoyrent.support.SupportContracts.Contact("PROPERTY",property),tenant);UUID id=UUID.randomUUID();var message=new com.enjoyrent.support.SupportContracts.Send("请问周末可以看房吗",id);support.send(conversation.id(),message,tenant);support.send(conversation.id(),message,tenant);assertThat(support.messages(conversation.id(),owner,1,10,OWNER).items()).hasSize(1);status(404,()->support.messages(conversation.id(),creator,1,10));status(409,()->support.send(conversation.id(),new com.enjoyrent.support.SupportContracts.Send("换内容不能复用消息标识",id),tenant));var notice=support.notices(owner,1,10,OWNER).items().getFirst();status(404,()->support.read(notice.id(),tenant));support.read(notice.id(),owner,OWNER);assertThat(support.notices(owner,1,10,OWNER).items().getFirst().readAt()).isNotNull();}

    /** 个人帖子包括本人下架记录，订单视角与未读始终限定本人，不受管理员或多身份扩权影响。 */
    @Test void userHubAndPerspectivesStayPersonal() {
        var own=promotion.publish(new PostInput("我的普通帖子","不需要创作者身份",List.of(),null,"浙江省","杭州市","西湖区"),tenant);
        promotion.publish(new PostInput("其他用户帖子","不同作者的内容",List.of(),null,"浙江省","杭州市","西湖区"),creator);
        promotion.hide(own.id(),new Hide(own.version(),"作者下架"),tenant);
        assertThat(promotion.myPosts(tenant,1,12).items()).extracting(item->item.id()).containsExactly(own.id());
        assertThat(promotion.myPosts(owner,1,12).total()).isZero();
        Booking booking=create(unit,tenant);
        assertThat(bookings.personalList(owner,"owner",1,10).items()).extracting(item->item.id()).containsExactly(booking.id());
        assertThat(bookings.personalList(owner,"tenant",1,10).total()).isZero();
        assertThat(bookings.personalList(admin,"tenant",1,10).total()).isZero();
        status(403,()->bookings.personalList(tenant,"owner",1,10));
        status(400,()->bookings.personalList(tenant,"invalid",1,10));
        var conversation=support.contact(new com.enjoyrent.support.SupportContracts.Contact("PROPERTY",property),tenant);
        support.send(conversation.id(),new com.enjoyrent.support.SupportContracts.Send("请问周末看房时间",UUID.randomUUID()),tenant);
        support.send(conversation.id(),new com.enjoyrent.support.SupportContracts.Send("可以确认一下吗",UUID.randomUUID()),tenant);
        assertThat(hub.unread(owner,OWNER).messages()).isEqualTo(1);
        status(404,()->hub.readConversation(conversation.id(),creator));
        hub.readConversation(conversation.id(),owner,OWNER);
        assertThat(hub.unread(owner,OWNER).messages()).isZero();
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.units[0].monthlyRentFen',100000) WHERE property_id=?",property);
        jdbc.update("INSERT INTO property_post_favorite(property_id,user_id) VALUES(?,?)",property,tenant.userId());
        var favoritePage=QueryBudget.read(jdbc,transactions,2,()->hub.favorites(tenant,1,12));
        assertThat(favoritePage.total()).isEqualTo(1);
        assertThat(favoritePage.items()).containsExactly(properties.publicDetail(property));
        assertThat(hub.favorites(owner,1,12).total()).isZero();
        jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?",property);
        assertThat(hub.favorites(tenant,1,12).total()).isZero();
    }

    /** 会话摘要只对参与人可见，昵称来自公开资料，最近留言决定列表顺序且空会话仍能读取。 */
    @Test void conversationSummariesArePrivateAndSorted() {
        jdbc.update("INSERT INTO user_profile(user_id,display_name,bio) VALUES(?,'窗边的房东','公开简介')",owner.userId());
        var first=support.contact(new com.enjoyrent.support.SupportContracts.Contact("PROPERTY",property),tenant);
        var second=support.contact(new com.enjoyrent.support.SupportContracts.Contact("PROPERTY",property),creator);
        var empty=support.conversations(tenant,1,10).items().getFirst();
        assertThat(empty.otherDisplayName()).isEqualTo("窗边的房东");
        assertThat(empty.lastMessage()).isNull();
        assertThat(empty.lastMessageAt()).isNull();
        support.send(first.id(),new com.enjoyrent.support.SupportContracts.Send("较早的留言",UUID.randomUUID()),tenant);
        jdbc.update("UPDATE consultation_message SET created_at=UTC_TIMESTAMP(3)-INTERVAL 1 DAY WHERE conversation_id=?",first.id());
        support.send(second.id(),new com.enjoyrent.support.SupportContracts.Send("最近的看房安排",UUID.randomUUID()),creator);
        var inbox=support.conversations(owner,1,10,OWNER);
        assertThat(inbox.items()).extracting(item->item.id()).containsExactly(second.id(),first.id());
        assertThat(inbox.items().getFirst().lastMessage()).isEqualTo("最近的看房安排");
        assertThat(inbox.items().getFirst().lastMessageAt()).isNotNull();
        assertThat(support.conversations(tenant,1,10).items()).extracting(item->item.id()).containsExactly(first.id());
        assertThat(support.conversations(admin,1,10).total()).isZero();
        assertThat(support.conversations(owner,2,1,OWNER).items()).extracting(item->item.id()).containsExactly(first.id());
    }

    /** 收藏不能重新公开隐藏帖子，申诉处理禁止自审，数据库拒绝改写操作记录。 */
    @Test void favoritesCasesAndAuditRespectBoundaries(){long post=post(unit,2000,0,creator);support.favorite(post,true,tenant);assertThat(support.favorites(tenant,1,10).items()).hasSize(1);var report=support.report(new com.enjoyrent.support.SupportContracts.Report("POST",post,"帖子中的描述需要管理员核查真实性",List.of()),tenant);status(403,()->support.resolve(report.id(),new com.enjoyrent.support.SupportContracts.Resolve(0,"本人不能审核自己的业务申诉"),new BusinessActor(tenant.userId(),Set.of("ROLE_ADMIN"))));status(403,()->support.resolve(report.id(),new com.enjoyrent.support.SupportContracts.Resolve(0,"关联房东不能审核自己推广房源的举报"),new BusinessActor(owner.userId(),Set.of("ROLE_ADMIN"))));promotion.hide(post,new Hide(0,"作者主动下架过期内容"),creator);assertThat(support.favorites(tenant,1,10).items()).isEmpty();assertThatThrownBy(()->jdbc.update("UPDATE operation_event SET detail='tampered'")).isInstanceOf(org.springframework.dao.DataAccessException.class);}

    /** 房间出租只影响本出租对象，后台时间补查明确记录为系统而非房东操作。 */
    @Test void rentedRoomDoesNotOccupyOtherRoomAndSystemAuditIsExplicit(){Booking booking=arrived(unit,tenant,0,10000);long other=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')",property);snapshot(List.of(unit,other));Intent intent=leases.create(booking.id(),action(booking.version()),owner);intent=leases.confirm(intent.id(),confirm(intent.version(),evidence(owner)),owner);intent=leases.confirm(intent.id(),confirm(intent.version(),evidence(tenant)),tenant);leases.review(intent.id(),new BookingContracts.Decision(intent.version(),true,"核实双方签约及线下首租支付凭证"),admin);assertThat(bookings.availability(property)).extracting(Availability::status).containsExactly("RENTED","AVAILABLE");status(409,()->create(unit,user("TENANT")));Reward reward=rewards.list(owner,1,10).items().getFirst();jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",reward.id());rewards.settle(reward.id());assertThat(support.events(admin,1,10).items()).anySatisfy(event->{assertThat(event.action()).isEqualTo("SETTLE");assertThat(event.actorKind()).isEqualTo("SYSTEM");assertThat(event.actorUserId()).isNull();});}

    /** 无故爽约必须经过真实申报后的48小时和独立核查凭证，不能以提前说明或沉默直接扣款。 */
    @Test void noShowRequiresOwnerReportGracePeriodAndIndependentProof(){Booking booking=accepted(unit,tenant,2000,0);booking=bookings.pay(booking.id(),tenant);Booking early=bookings.explain(booking.id(),action(booking.version()),tenant);assertThat(jdbc.queryForObject("SELECT no_show_reported_at FROM booking WHERE id=?",Timestamp.class,booking.id())).isNull();status(409,()->bookings.explain(early.id(),action(early.version()),owner));jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3)-INTERVAL 1 HOUR WHERE id=?",booking.id());Booking review=bookings.explain(early.id(),action(early.version()),owner);jdbc.update("UPDATE booking SET no_show_reported_at=UTC_TIMESTAMP(3)-INTERVAL 49 HOUR WHERE id=?",booking.id());status(409,()->bookings.review(review.id(),new Review(review.version(),"NO_SHOW","不能仅凭没有回复判无故爽约"),admin));Booking result=bookings.review(review.id(),new Review(review.version(),"NO_SHOW","管理员核实双方联系记录与独立接待凭证",List.of(evidence(admin))),admin);assertThat(result.status()).isEqualTo("NO_SHOW");assertThat(result.paymentStatus()).isEqualTo("COMPENSATED");assertThat(wallet.summary(owner).frozenFen()).isZero();assertThat(rewards.list(owner,1,10).items()).isEmpty();}

    /** 到场去重采用连续30天窗口，窗口内跨房间不计奖，满30天后可形成新奖励。 */
    @Test void rollingThirtyDayWindowHonorsBoundary(){arrived(unit,tenant,2000,0);jdbc.update("UPDATE attendance_window SET window_started_at=UTC_TIMESTAMP(3)-INTERVAL 30 DAY+INTERVAL 1 MINUTE WHERE tenant_user_id=? AND verified_owner_id=?",tenant.userId(),verified);long two=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')",property),three=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_C')",property);snapshot(List.of(unit,two,three));for(long next:List.of(two,three)){if(next==three)jdbc.update("UPDATE attendance_window SET window_started_at=UTC_TIMESTAMP(3)-INTERVAL 30 DAY WHERE tenant_user_id=? AND verified_owner_id=?",tenant.userId(),verified);long post=post(next,2000,0,creator);promotion.touch(post,tenant);Booking b=create(next,tenant);b=bookings.accept(b.id(),action(b.version()),owner);arrive(b,tenant);}assertThat(rewards.list(owner,1,10).items()).hasSize(2);assertThat(wallet.summary(owner).frozenFen()).isEqualTo(4000);}

    /** 下架和撤销停止新推广，但已接受并有效到场的成交归属与完整预算保障继续保留。 */
    @Test void historicalAcceptedRightsSurviveUnpublishingAndRevocation(){Booking booking=arrived(unit,tenant,2000,100000);Cooperation c=promotion.mine(creator,1,10).items().getFirst();promotion.revoke(c.id(),new Hide(c.version(),"停止新的推广授权"),creator);jdbc.update("UPDATE rental_property SET published=FALSE WHERE id=?",property);Intent intent=leases.create(booking.id(),action(booking.version()),owner);assertThat(intent.source().cooperationId()).isEqualTo(c.id());assertThat(wallet.summary(owner).frozenFen()).isEqualTo(102000);status(409,()->create(unit,user("TENANT")));}

    /** 有效预约期间地址和房间结构不能直接改动，普通文字可下架重审，取消后才允许结构变更。 */
    @Test void propertyStructureGuardUsesRealBookingState(){
        long ownership=material(owner,"PROPERTY_OWNERSHIP","PRIVATE"),photo=material(owner,"PUBLIC_IMAGE","PUBLIC");
        jdbc.update("INSERT INTO owner_housing_application(applicant_user_id,request_id,legal_name,certificate_file_ids_json,certificate_number,property_location,status,reviewer_user_id,reviewed_at) VALUES(?,UUID(),'虚构姓名',JSON_ARRAY(?),'虚构证号','虚构地址甲','APPROVED',?,UTC_TIMESTAMP(3))",
                owner.userId(),ownership,admin.userId());
        var original=propertyInput("真实结构约束测试","虚构地址甲",10,ownership,photo);
        var propertyView=properties.create(original,owner);propertyView=properties.submit(propertyView.id(),new com.enjoyrent.catalog.dto.CatalogContracts.Version(propertyView.version()),owner);
        propertyView=properties.review(propertyView.id(),new com.enjoyrent.catalog.dto.CatalogContracts.Review(propertyView.version(),true,"虚构产权材料核对通过"),admin);
        propertyView=properties.publish(propertyView.id(),new com.enjoyrent.catalog.dto.CatalogContracts.Publication(propertyView.version(),true),owner);
        Booking booking=create(propertyView.units().getFirst().id(),tenant);long id=propertyView.id(),version=propertyView.version();
        status(409,()->properties.edit(id,new com.enjoyrent.catalog.dto.CatalogContracts.Edit(version,propertyInput("结构变更","虚构地址甲",20,ownership,photo)),owner));
        var edited=properties.edit(id,new com.enjoyrent.catalog.dto.CatalogContracts.Edit(version,propertyInput("仅更新描述标题","虚构地址甲",10,ownership,photo)),owner);
        assertThat(edited.published()).isFalse();assertThat(edited.status()).isEqualTo("DRAFT");
        bookings.cancel(booking.id(),action(booking.version()),owner);
        var structural=properties.edit(id,new com.enjoyrent.catalog.dto.CatalogContracts.Edit(edited.version(),propertyInput("取消预约后调整结构","虚构地址甲",20,ownership,photo)),owner);
        assertThat(structural.units().getFirst().area()).isEqualByComparingTo("20");
    }

    /** 独立预约款事件和分录都拒绝改删，不依赖其他测试留下记录。 */
    @Test void depositLedgerCannotBeChangedOrDeleted(){Booking booking=accepted(unit,tenant,2000,0);bookings.pay(booking.id(),tenant);assertThatThrownBy(()->jdbc.update("UPDATE deposit_transaction SET reason='tampered' WHERE booking_id=?",booking.id())).isInstanceOf(org.springframework.dao.DataAccessException.class);assertThatThrownBy(()->jdbc.update("DELETE FROM deposit_entry WHERE transaction_id IN (SELECT id FROM deposit_transaction WHERE booking_id=?)",booking.id())).isInstanceOf(org.springframework.dao.DataAccessException.class);}

    /** 构造具备真实材料和单个出租对象的房源编辑输入。 */
    private com.enjoyrent.catalog.dto.CatalogContracts.Write propertyInput(String title,String address,int area,long ownership,long photo){return new com.enjoyrent.catalog.dto.CatalogContracts.Write(com.enjoyrent.catalog.dto.CatalogContracts.RentalMode.WHOLE,title,"测试市","测试区","虚构小区",address,"虚构房源结构测试描述",ownership,List.of(photo),List.of(new com.enjoyrent.catalog.dto.CatalogContracts.UnitInput("WHOLE","整套",java.math.BigDecimal.valueOf(area),100000)));}
    /** 创建适合业务校验的虚构材料元数据，不访问业务存储。 */
    private long material(BusinessActor actor,String purpose,String visibility){return insert("INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,visibility,purpose,status,sha256) VALUES(?,?,'test.png','image/png',1,?,?,'READY',?)",actor.userId(),"fixture/"+UUID.randomUUID()+".png",visibility,purpose,"0".repeat(64));}

    /** 按办理截止时间查找租客的成交意向，覆盖不在首屏的记录。 */
    @Test void tenantIntentScheduleLocatesTheRecordByDeadlineAcrossPages() {
        var booking = arrived(unit, tenant, 2000, 0);
        var earlierId = leases.create(booking.id(), action(booking.version()), owner);
        leases.cancel(earlierId.id(), action(earlierId.version()), tenant);
        var laterId = leases.create(booking.id(), action(booking.version()), owner);
        long privateFile = evidence(owner);
        leases.confirm(laterId.id(), confirm(laterId.version(),privateFile), owner);
        jdbc.update("UPDATE lease_intent SET deadline=UTC_TIMESTAMP(3)+INTERVAL 2 DAY WHERE id=?", earlierId.id());

        var first = leases.tenantSchedule(tenant, 1, 1, null);
        assertThat(first.total()).isEqualTo(2);
        assertThat(first.items().getFirst().id()).isEqualTo(laterId.id());
        assertThat(first.items().getFirst().home().unitName()).isEqualTo("测试房间");
        var target = leases.tenantSchedule(tenant, 1, 1, earlierId.id());
        assertThat(target.page()).isEqualTo(2);
        assertThat(target.items().getFirst().id()).isEqualTo(earlierId.id());
        assertThat(leases.tenantSchedule(new BusinessActor(tenant.userId(),Set.of("ROLE_TENANT","ROLE_ADMIN")),
                1,1,laterId.id()).items().getFirst().ownerEvidence()).isEmpty();
        status(404, () -> leases.tenantSchedule(admin, 1, 1, laterId.id()));
    }

    /** 外部客户端提交纳秒时间时先规范成数据库毫秒精度，相同请求重试不会被错误判作不同参数。 */
    @Test void timePrecisionIsCanonicalBeforeIdempotency(){Instant expiry=Instant.now().plus(Duration.ofDays(30)).with(java.time.temporal.ChronoField.NANO_OF_SECOND,123456789);Offer offer=new Offer(unit,2000,100000,expiry,UUID.randomUUID());Cooperation c=promotion.offer(offer,creator);assertThat(promotion.offer(offer,creator).id()).isEqualTo(c.id());assertThat(c.expiresAt().getNano()).isEqualTo(123000000);Instant starts=Instant.now().plus(Duration.ofHours(3)).with(java.time.temporal.ChronoField.NANO_OF_SECOND,123456789);Create request=new Create(unit,starts,UUID.randomUUID());Booking booking=bookings.create(request,tenant);assertThat(bookings.create(request,tenant).id()).isEqualTo(booking.id());assertThat(booking.startsAt().getNano()).isEqualTo(123000000);}

    /** 创建独立虚构账户和角色。 */
    private BusinessActor user(String role){long id=insert("INSERT INTO app_user(username,password_hash) VALUES(?,'test-only')","flow_"+UUID.randomUUID().toString().replace("-","").substring(0,20));jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,?)",id,role);return new BusinessActor(id,Set.of("ROLE_"+role));}
    /** 通过JDBC生成测试记录并取回主键。 */
    private long insert(String sql,Object... args){var holder=new org.springframework.jdbc.support.GeneratedKeyHolder();jdbc.update(c->{var p=c.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);return p;},holder);return Objects.requireNonNull(holder.getKey()).longValue();}
    /** 装入公开最小内容快照，文件服务另有真实验证测试。 */
    private void snapshot(List<Long> units){String members=units.stream().map(id->"{\"id\":"+id+",\"code\":\"ROOM_A\",\"name\":\"测试房间\",\"area\":20,\"monthlyRentFen\":150000}").collect(java.util.stream.Collectors.joining(","));String data="{\"input\":{\"province\":\"浙江省\",\"city\":\"杭州\",\"district\":\"西湖区\",\"rentalMode\":\"ROOM\",\"title\":\"虚构测试房源\",\"address\":\"虚构私有地址\",\"photoFileIds\":["+publicPhoto(owner)+"]},\"units\":["+members+"]}";jdbc.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,?) ON DUPLICATE KEY UPDATE snapshot_json=VALUES(snapshot_json)",property,data);}
    /** 生成毫秒精度报价，避免数据库时间截断造成测试差异。 */
    private Offer offer(long unit,long arrival,long deal){return new Offer(unit,arrival,deal,Instant.now().plus(Duration.ofDays(30)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS),UUID.randomUUID());}
    /** 为一个出租对象接受合作并发布卡片。 */
    private long post(long unit,long arrival,long deal,BusinessActor creator){Cooperation c=promotion.offer(offer(unit,arrival,deal),creator);c=promotion.decide(c.id(),new PromotionContracts.Decision(c.version(),true,"同意报价"),owner);return promotion.publish(new PostInput("虚构测试推广","测试正文",List.of(publicPhoto(creator)),c.id()),creator).id();}
    /** 创建可被本人推广帖引用的公开图片记录，不接触实际上传文件。 */
    private long publicPhoto(BusinessActor actor){return insert("INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,visibility,purpose,status,sha256) VALUES(?,?,'test.png','image/png',1,'PUBLIC','PUBLIC_IMAGE','READY',?)",actor.userId(),"public/"+UUID.randomUUID()+".png","0".repeat(64));}
    /** 创建不依赖真实HTTP的预约。 */
    private Booking create(long unit,BusinessActor actor){return bookings.create(new Create(unit,Instant.now().plus(Duration.ofHours(3)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS),UUID.randomUUID()),actor);}
    /** 生成有充分预算的推广预约并接受。 */
    private Booking accepted(long unit,BusinessActor tenant,long arrival,long deal){long p=post(unit,arrival,deal,creator);promotion.touch(p,tenant);demo.topUp(new TopUp("LARGE",UUID.randomUUID()),owner);demo.topUp(new TopUp("MEDIUM",UUID.randomUUID()),owner);Booking booking=create(unit,tenant);return bookings.accept(booking.id(),action(booking.version()),owner);}
    /** 在服务层准备完整有效到场。 */
    private Booking arrived(long unit,BusinessActor tenant,long arrival,long deal){return arrive(accepted(unit,tenant,arrival,deal),tenant);}
    /** 将测试预约时间置于当前核验窗口并提交一次性码。 */
    private Booking arrive(Booking booking,BusinessActor tenant){Booking paid=bookings.pay(booking.id(),tenant);jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=?",paid.id());Code code=bookings.code(paid.id(),tenant);return bookings.verify(paid.id(),new Verify(paid.version(),code.code()),owner);}
    /** 构造带明确原因的状态变更。 */
    private Action action(long version){return new Action(version,"独立测试操作依据");}
    /** 创建只属于本人的私有成交凭证记录。 */
    private long evidence(BusinessActor actor){return insert("INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,visibility,purpose,status,sha256) VALUES(?,?,'test.png','image/png',1,'PRIVATE','LEASE_EVIDENCE','READY',?)",actor.userId(),"private/"+UUID.randomUUID()+".png","0".repeat(64));}
    /** 构造双方必须分别提交的成交声明。 */
    private Confirm confirm(long version,long file){return new Confirm(version,true,true,List.of(file));}
    /** 等待后发起预算竞争，保留真实业务错误状态。 */
    private int acceptAfter(CountDownLatch start,long id) throws Exception {start.await();try{bookings.accept(id,action(0),owner);return 200;}catch(ResponseStatusException e){return e.getStatusCode().value();}}
    /** 要求领域拒绝具有准确状态，不把SQL异常误判为成功防护。 */
    private void status(int code,org.assertj.core.api.ThrowableAssert.ThrowingCallable call){assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(code));}

    /** 纯数据库工作流测试配置，复用资金组件并增加领域服务与真实文件映射。 */
    @org.springframework.boot.test.context.TestConfiguration @Import({BusinessStore.class,com.enjoyrent.support.UserHubService.class,com.enjoyrent.promotion.PromotionMapperTestConfiguration.class,CooperationService.class,CommunityPostService.class,CreatorWorkspaceService.class,CreatorManagementService.class,PromotionSourceService.class,PromotionContextService.class,PromotionEventService.class,DiscoveryService.class,com.enjoyrent.promotion.ranking.HomeRankQuery.class,PromotionService.class,FileReferenceValidator.class,DepositService.class,BookingService.class,LeaseService.class,RewardService.class,com.enjoyrent.booking.service.ContractService.class,com.enjoyrent.booking.service.RentService.class,com.enjoyrent.support.SupportService.class,com.enjoyrent.catalog.service.PropertyService.class,com.enjoyrent.catalog.PropertyDirectCacheTestConfig.class,com.enjoyrent.owner.service.ReviewAuditService.class})
    public static class Config extends WalletPersistenceIT.Config {
        /** 创建装入全部正式增量SQL的独立测试库。 */
        @Override @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception{return new WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql","create_promotion_tables.sql","create_discovery_tables.sql","create_booking_tables.sql","extend_wallet_for_rewards.sql","create_support_tables.sql","create_contract_rent_tables.sql","create_property_post_tables.sql","create_social_notification_tables.sql","create_post_comment_tables.sql","create_post_share_tables.sql");}
        /** 为工作流注册真实MyBatis映射，仍不扫描或启动Web组件。 */
        @Override @Bean SqlSessionFactory factory(DataSource source) throws Exception {var factory=new MybatisSqlSessionFactoryBean();factory.setDataSource(source);var config=new MybatisConfiguration();config.setMapUnderscoreToCamelCase(true);for(Class<?> type:List.of(WalletAccountMapper.class,WalletLedgerMapper.class,WalletReservationMapper.class,FileObjectMapper.class,com.enjoyrent.catalog.mapper.PropertyMapper.class,com.enjoyrent.catalog.mapper.PropertyRevisionMapper.class,com.enjoyrent.catalog.mapper.RentalUnitMapper.class,com.enjoyrent.owner.mapper.OwnerApplicationMapper.class,com.enjoyrent.owner.mapper.ReviewEventMapper.class))config.addMapper(type);factory.setConfiguration(config);return factory.getObject();}
        /** 注册真实房源状态映射。 */
        @Bean com.enjoyrent.catalog.mapper.PropertyMapper properties(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(com.enjoyrent.catalog.mapper.PropertyMapper.class);}
        /** 注册不可变内容版本映射。 */
        @Bean com.enjoyrent.catalog.mapper.PropertyRevisionMapper revisions(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(com.enjoyrent.catalog.mapper.PropertyRevisionMapper.class);}
        /** 注册稳定出租对象映射。 */
        @Bean com.enjoyrent.catalog.mapper.RentalUnitMapper units(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(com.enjoyrent.catalog.mapper.RentalUnitMapper.class);}
        /** 注册已核实产权人关联查询。 */
        @Bean com.enjoyrent.owner.mapper.OwnerApplicationMapper owners(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(com.enjoyrent.owner.mapper.OwnerApplicationMapper.class);}
        /** 注册身份和房源审核事件映射。 */
        @Bean com.enjoyrent.owner.mapper.ReviewEventMapper reviewEvents(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(com.enjoyrent.owner.mapper.ReviewEventMapper.class);}
        /** 注册文件数据映射。 */
        @Bean FileObjectMapper fileMapper(SqlSessionFactory factory){return new SqlSessionTemplate(factory).getMapper(FileObjectMapper.class);}
        /** 使用正式JSON实现处理持久化快照。 */
        @Bean ObjectMapper json(){return new ObjectMapper();}
        /** 为领域SQL组件注册同一个事务数据源。 */
        @Bean com.enjoyrent.booking.mq.BookingOutbox bookingOutbox(JdbcTemplate jdbc) {
            return new com.enjoyrent.booking.mq.BookingOutbox(jdbc);
        }
        /** 为领域查询和发件箱使用同一个事务数据源。 */
        @Bean org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate namedJdbc(JdbcTemplate jdbc){return new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);}
        /** 在隔离库同一数据源上完成测试建数与持久化断言。 */
        @Bean JdbcTemplate jdbc(DataSource source){return new JdbcTemplate(source);}
    }
}
