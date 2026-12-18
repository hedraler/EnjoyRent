package com.enjoyrent.wallet;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.owner.workspace.OwnerWorkspaceService;
import com.enjoyrent.promotion.dto.*;
import com.enjoyrent.promotion.service.*;
import com.enjoyrent.support.notice.BusinessNoticeService;
import com.enjoyrent.wallet.dto.WalletContracts.TopUp;
import com.enjoyrent.wallet.service.WalletDemoService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import javax.sql.DataSource;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

/** 在随机独立MySQL库验证合同签署、日历分期和租金支付。覆盖真实角色、幂等、并发与整笔事务回滚，不启动HTTP服务器或操作业务库。 */
@SpringJUnitConfig({WorkflowPersistenceIT.Config.class, BusinessNoticeService.class, OwnerWorkspaceService.class})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class ContractPersistenceIT {
    @Autowired ContractService contracts;
    @Autowired BusinessNoticeService inbox;
    @Autowired OwnerWorkspaceService workspace;
    @Autowired RentService rents;
    @Autowired BookingService bookings;
    @Autowired LeaseService leases;
    @Autowired RewardService rewardService;
    @Autowired PromotionService promotion;
    @Autowired WalletDemoService demo;
    @Autowired DataSource source;
    @Autowired PlatformTransactionManager transactions;
    JdbcTemplate jdbc;
    BusinessActor owner,tenant,creator,other;
    long unit,property;

    /** 为每个场景创建独立房东、租客和可出租房间。 */
    @BeforeEach void setup(){
        jdbc=new JdbcTemplate(source);owner=user("OWNER");tenant=user("TENANT");creator=user("CREATOR");other=user("TENANT");
        long identity=insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'合同测试房东')",UUID.randomUUID().toString().replace("-","")+"0".repeat(32));
        jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)",owner.userId(),identity);
        property=insert("INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published) VALUES(?,?,'WHOLE',?,'APPROVED',TRUE)",owner.userId(),identity,UUID.randomUUID().toString().replace("-","")+"0".repeat(32));
        unit=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'WHOLE')",property);
        jdbc.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,?)",property,"{\"input\":{\"title\":\"合同测试房源\",\"address\":\"私有测试地址\"},\"units\":[{\"id\":"+unit+"}]}");
    }

    /** 按真实用户名签署，首付抵扣预约款、自动成交和独立奖励生成，后续期次按全额支付。 */
    @Test void signingFirstRentAndLaterPeriodsCompleteOnline(){
        Booking arrived=arrived(true);Contract invited=invite(arrived,4,3,100000);
        assertThat(invited.status()).isEqualTo("PENDING_SIGNATURE");assertThat(invited.bills()).hasSize(2);
        assertThat(invited.ownerUsername()).isEqualTo(username(owner));assertThat(invited.availableCreditFen()).isEqualTo(5000);
        Contract signed=sign(invited);assertThat(signed.tenantSignature()).isEqualTo(username(tenant));assertThat(signed.status()).isEqualTo("SIGNED");
        assertThat(contracts.sign(signed.id(),new Sign(invited.version(),invited.bodySha256()),tenant).tenantSignedAt()).isEqualTo(signed.tenantSignedAt());
        Pay request=new Pay(UUID.randomUUID());Contract active=rents.pay(signed.bills().getFirst().id(),request,tenant);
        assertThat(active.status()).isEqualTo("ACTIVE");assertThat(active.bills().getFirst().creditFen()).isEqualTo(5000);
        assertThat(active.bills().getFirst().paidFen()).isEqualTo(295000);
        assertThat(bookings.detail(arrived.id(),tenant).paymentStatus()).isEqualTo("RENT_CREDIT");
        assertThat(leases.detail(active.intentId(),tenant).status()).isEqualTo("ACTIVE");
        rents.pay(active.bills().getFirst().id(),request,tenant);rents.pay(active.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant);
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE bill_id=?",active.bills().getFirst().id())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM reward_claim WHERE intent_id=? AND kind='DEAL_REWARD'",active.intentId())).isEqualTo(1);
        Contract complete=rents.pay(active.bills().getLast().id(),new Pay(UUID.randomUUID()),tenant);
        assertThat(complete.bills().getLast().paidFen()).isEqualTo(100000);assertThat(complete.bills().getLast().creditFen()).isZero();
        assertThat(complete.bills()).allSatisfy(b->assertThat(b.status()).isEqualTo("PAID"));
        assertThat(bookings.availability(property).getFirst().status()).isEqualTo("RENTED");
    }

    /** 月底起租及最后不足一周期时仍按完整月计费，账期衔接且到期时间按上海时区确定。 */
    @Test void calendarPeriodsAndShortFinalCycleAreStable(){
        Booking arrived=arrived(false);LocalDate start=LocalDate.of(LocalDate.now(ContractService.RENT_ZONE).getYear()+2,1,31);
        Contract contract=contracts.invite(arrived.id(),new Invite(arrived.version(),start,7,3,200000),owner);
        assertThat(contract.bills()).extracting(Bill::amountFen).containsExactly(600000L,600000L,200000L);
        assertThat(contract.bills().get(0).periodEnd()).isEqualTo(start.plusMonths(3));
        assertThat(contract.bills().get(1).periodStart()).isEqualTo(contract.bills().getFirst().periodEnd());
        assertThat(contract.bills().getLast().periodEnd()).isEqualTo(start.plusMonths(7));
        assertThat(contract.bills().get(1).dueAt()).isEqualTo(start.plusMonths(3).atStartOfDay(ContractService.RENT_ZONE).toInstant());
    }

    /** 合同内容固定，重复相同邀请返回原合同，修改条款和未到场发送被拒绝。 */
    @Test void invitationsAreFrozenAndRequireAttendance(){
        Booking booking=created();status(409,()->invite(booking,12,1,100000));
        Booking arrived=arrive(booking);Contract contract=invite(arrived,12,1,100000);
        assertThat(invite(arrived,12,1,100000).id()).isEqualTo(contract.id());
        status(409,()->invite(arrived,12,1,200000));
        assertThat(contracts.detail(contract.id(),tenant).bodySha256()).isEqualTo(contract.bodySha256());
        status(400,()->contracts.invite(arrived.id(),new Invite(arrived.version(),LocalDate.now(ContractService.RENT_ZONE),12,2,100000),owner));
    }

    /** 合同仅向双方和管理员开放，只有指定租客可签署付款，合同摘要也必须一致。 */
    @Test void signaturesAndPaymentsCannotBeForged(){
        Contract contract=invite(arrived(false),3,1,100000);
        long billId = contract.bills().getFirst().id();
        Contract tenantBill = contracts.tenantBill(billId, tenant);
        assertThat(tenantBill.id()).isEqualTo(contract.id());
        assertThat(tenantBill.home().title()).isEqualTo("合同测试房源");
        status(404, () -> contracts.tenantBill(billId, owner));
        status(404, () -> contracts.tenantBill(billId, other));
        status(404,()->contracts.detail(contract.id(),other));assertThat(contracts.list(other,1,10).total()).isZero();
        status(404,()->contracts.sign(contract.id(),new Sign(contract.version(),contract.bodySha256()),owner));
        status(409,()->contracts.sign(contract.id(),new Sign(contract.version(),"0".repeat(64)),tenant));
        status(404,()->rents.pay(contract.bills().getFirst().id(),new Pay(UUID.randomUUID()),other));
        status(409,()->rents.pay(contract.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant));
        Contract signed=sign(contract);status(404,()->rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID()),owner));
        status(409,()->rents.pay(signed.bills().get(1).id(),new Pay(UUID.randomUUID()),tenant));
    }

    /** 单方已提交线下凭证后，不能通过新邀请覆盖线下签约及首租的确认语义。 */
    @Test void offlineConfirmationCannotTurnIntoAnOnlineSignature() {
        var visit = arrived(false);
        var draft = leases.create(visit.id(), new Action(visit.version(), "约定线下签约"), owner);
        long proof = insert("""
                INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,
                    visibility,purpose,status,sha256) VALUES(?,?,'lease.png','image/png',1,'PRIVATE','LEASE_EVIDENCE','READY',?)
                """, tenant.userId(), "private/" + UUID.randomUUID() + ".png", "0".repeat(64));
        var confirmed = leases.confirm(draft.id(), new Confirm(draft.version(), true, true, List.of(proof)), tenant);
        status(409, () -> invite(visit, 3, 1, 100000));
        assertThat(leases.detail(draft.id(), tenant)).isEqualTo(confirmed);
        assertThat(count("SELECT COUNT(*) FROM lease_contract WHERE intent_id=?", draft.id())).isZero();
        leases.cancel(draft.id(), new Action(confirmed.version(), "经双方核对另行发起新合同"), tenant);
        assertThat(invite(visit, 3, 1, 100000).status()).isEqualTo("PENDING_SIGNATURE");
    }

    /** 后台补查尚未触发时，逾期意向也不能发出一份已经失效的合同。 */
    @Test void expiredDraftCannotIssueAContractBeforeDeadlineScan() {
        var visit = arrived(false);
        var draft = leases.create(visit.id(), new Action(visit.version(), "待双方核对"), owner);
        jdbc.update("UPDATE lease_intent SET deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", draft.id());
        status(409, () -> invite(visit, 3, 1, 100000));
        assertThat(count("SELECT COUNT(*) FROM lease_contract WHERE intent_id=?", draft.id())).isZero();
        leases.expire(draft.id());
        var valid = invite(visit, 3, 1, 100000);
        assertThat(valid.intentId()).isNotEqualTo(draft.id());
        assertThat(invite(visit, 3, 1, 100000).id()).isEqualTo(valid.id());
    }

    /** 一笔成交奖励只能对应一次有效到场，合同到期后重用原订单时在生成账单前返回冲突。 */
    @Test void endedPromotedContractCannotBillTwiceForOneArrival() {
        var visit = arrived(true);
        var signed = sign(invite(visit, 1, 1, 100000));
        var active = rents.pay(signed.bills().getFirst().id(), new Pay(UUID.randomUUID()), tenant);
        leases.end(active.intentId(), new Action(leases.detail(active.intentId(), owner).version(), "经双方申请核准解约"),
                user("ADMIN"));
        status(409, () -> invite(visit, 1, 1, 100000));
        assertThat(count("SELECT COUNT(*) FROM lease_intent WHERE booking_id=?", visit.id())).isOne();
        assertThat(count("SELECT COUNT(*) FROM reward_claim WHERE booking_id=? AND kind='DEAL_REWARD'", visit.id())).isOne();
        assertThat(count("SELECT COUNT(*) FROM rent_bill WHERE contract_id=?", active.id())).isOne();
    }

    /** 线上合同不能走旧版上传凭证路径伪造成交。 */
    @Test void legacyConfirmationCannotBypassOnlineRent(){
        Contract contract=invite(arrived(false),3,1,100000);
        var initialIntent=leases.detail(contract.intentId(),owner);
        status(409,()->leases.confirm(initialIntent.id(),new Confirm(initialIntent.version(),true,true,List.of()),owner));
        sign(contract);var signedIntent=leases.detail(contract.intentId(),owner);long intentId=signedIntent.id(),version=signedIntent.version();
        status(409,()->leases.review(intentId,new Decision(version,true,"禁止人工绕过线上首期付款"),user("ADMIN")));
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE bill_id=?",contract.bills().getFirst().id())).isZero();
    }

    /** 已退款预约款不再抵扣首期租金，50元整笔抵扣时也允许本次模拟支付为零。 */
    @Test void refundedAndFullyCreditedDepositsHaveCorrectAmounts(){
        Booking arrived=arrived(false);arrived=bookings.notRenting(arrived.id(),new Action(arrived.version(),"先退款后仍决定承租"),tenant);
        Contract contract=sign(invite(arrived,1,1,5000));Contract paid=rents.pay(contract.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant);
        assertThat(paid.bills().getFirst().creditFen()).isZero();assertThat(paid.bills().getFirst().paidFen()).isEqualTo(5000);
        assertThat(bookings.detail(arrived.id(),tenant).paymentStatus()).isEqualTo("REFUNDED");
    }

    /** 首期全部由未退款预约款抵扣时仍保存完整付款及成交记录。 */
    @Test void depositCanCoverEntireFirstBill(){
        Contract signed=sign(invite(arrived(false),1,1,5000));Contract paid=rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant);
        assertThat(paid.status()).isEqualTo("ACTIVE");assertThat(paid.bills().getFirst().paidFen()).isZero();assertThat(paid.bills().getFirst().creditFen()).isEqualTo(5000);
    }

    /** 两个并发首付请求最多生成一次租金、预约款抵扣和成交奖励。 */
    @Test void concurrentFirstPaymentsAreIdempotent() throws Exception {
        Contract signed=sign(invite(arrived(true),3,1,100000));long bill=signed.bills().getFirst().id();CountDownLatch start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->{start.await();return rents.pay(bill,new Pay(UUID.randomUUID()),tenant);});
            var b=pool.submit(()->{start.await();return rents.pay(bill,new Pay(UUID.randomUUID()),tenant);});start.countDown();
            assertThat(a.get(10,TimeUnit.SECONDS).status()).isEqualTo("ACTIVE");assertThat(b.get(10,TimeUnit.SECONDS).status()).isEqualTo("ACTIVE");
        }
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE bill_id=?",bill)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=? AND kind='RENT_CREDIT'",signed.bookingId())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM reward_claim WHERE intent_id=?",signed.intentId())).isEqualTo(1);
    }

    /** 与七天退款并发时，首付要么使用预约款，要么收全额，不能同时退款和抵扣。 */
    @Test void firstRentAndDepositRefundAreExclusive() throws Exception {
        Contract signed=sign(invite(arrived(false),3,1,100000));jdbc.update("UPDATE booking SET arrived_at=UTC_TIMESTAMP(3)-INTERVAL 8 DAY WHERE id=?",signed.bookingId());CountDownLatch start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->{start.await();return rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant);});
            var b=pool.submit(()->{start.await();bookings.refundDue(signed.bookingId());return true;});start.countDown();
            Contract paid=a.get(10,TimeUnit.SECONDS);b.get(10,TimeUnit.SECONDS);
            String status=bookings.detail(signed.bookingId(),tenant).paymentStatus();
            assertThat(status).isIn("REFUNDED","RENT_CREDIT");
            assertThat(count("""
                    SELECT COUNT(*) FROM deposit_transaction t JOIN deposit_entry e ON e.transaction_id=t.id
                    WHERE t.booking_id=? AND t.kind IN ('REFUND','RENT_CREDIT')
                      AND e.kind=t.kind AND e.amount_fen=t.amount_fen AND t.amount_fen=5000
                    """, signed.bookingId())).isOne();
            assertThat(count("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=? AND kind<>'PAY'", signed.bookingId())).isOne();
            assertThat(paid.bills().getFirst().creditFen()).isEqualTo(status.equals("REFUNDED")?0:5000);
            assertThat(paid.bills().getFirst().paidFen()).isEqualTo(status.equals("REFUNDED")?100000:95000);
            System.out.printf("WORKFLOW_REFUND_CREDIT disposal=%s dispositionRows=1 amountFen=5000 firstRentPaidFen=%d%n",
                    status,paid.bills().getFirst().paidFen());
        }
    }

    /** 首付之后外层失败时整笔回滚，合同仍待付款且预约款保持托管。 */
    @Test void firstPaymentRollsBackAsOneBusinessTransaction(){
        Contract signed=sign(invite(arrived(true),3,1,100000));long bill=signed.bills().getFirst().id();
        assertThatThrownBy(()->new TransactionTemplate(transactions).executeWithoutResult(state->{rents.pay(bill,new Pay(UUID.randomUUID()),tenant);throw new IllegalStateException("模拟后续失败");})).isInstanceOf(IllegalStateException.class);
        assertThat(contracts.detail(signed.id(),tenant).status()).isEqualTo("SIGNED");assertThat(bookings.detail(signed.bookingId(),tenant).paymentStatus()).isEqualTo("PAID");
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE bill_id=?",bill)).isZero();assertThat(count("SELECT COUNT(*) FROM reward_claim WHERE intent_id=?",signed.intentId())).isZero();
    }

    /** 取消或超时会关闭所有未付账单，并释放该出租对象及成交预留。 */
    @Test void expiredSignedContractCannotBePaid(){
        Contract signed=sign(invite(arrived(true),3,1,100000));
        jdbc.update("UPDATE lease_contract SET deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",signed.id());jdbc.update("UPDATE lease_intent SET deadline=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",signed.intentId());
        status(409,()->rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant));leases.expire(signed.intentId());leases.expire(signed.intentId());
        Contract expired=contracts.detail(signed.id(),owner);assertThat(expired.status()).isEqualTo("EXPIRED");assertThat(expired.bills()).allSatisfy(b->assertThat(b.status()).isEqualTo("CANCELLED"));
    }

    /** 合同取消后不能签署，重复取消保持幂等。 */
    @Test void cancelledInvitationCannotBeSigned(){
        Contract contract=invite(arrived(false),3,1,100000);Contract cancelled=contracts.cancel(contract.id(),new Action(contract.version(),"双方协商取消当前合同邀请"),tenant);
        assertThat(cancelled.status()).isEqualTo("CANCELLED");assertThat(contracts.cancel(contract.id(),new Action(contract.version(),"重复取消"),tenant).status()).isEqualTo("CANCELLED");
        status(409,()->sign(contract));
    }

    /** 付款标识不能跨账单复用，已付租金记录不能被直接改删。 */
    @Test void paymentRequestsAndLedgerAreProtected(){
        Contract signed=sign(invite(arrived(false),3,1,100000));Pay request=new Pay(UUID.randomUUID());Contract paid=rents.pay(signed.bills().getFirst().id(),request,tenant);
        status(409,()->rents.pay(paid.bills().get(1).id(),request,tenant));
        long id=paid.bills().getFirst().paymentId();
        assertThatThrownBy(()->jdbc.update("UPDATE rent_payment SET paid_fen=paid_fen WHERE id=?",id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update("DELETE FROM rent_payment WHERE id=?",id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    /** 到期通知不重复，租期结束后释放房间但保留未付款记录。 */
    @Test void remindersAndNaturalEndAreIdempotent(){
        Contract paid=rents.pay(sign(invite(arrived(false),3,1,100000)).bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant);long bill=paid.bills().get(1).id();
        jdbc.update("UPDATE rent_bill SET due_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",bill);rents.remind(bill);rents.remind(bill);
        assertThat(count("SELECT COUNT(*) FROM operation_event WHERE subject_type='RENT_BILL' AND subject_id=? AND action='DUE'",bill)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM rent_bill WHERE id=? AND status='PENDING' AND notified_at IS NOT NULL",bill)).isOne();
        LocalDate today = LocalDate.now(ContractService.RENT_ZONE);
        jdbc.update("UPDATE lease_contract SET start_date=?,end_date=? WHERE id=?",java.sql.Date.valueOf(today.minusMonths(4)),java.sql.Date.valueOf(today.plusDays(1)),paid.id());
        rents.endDue(paid.id());
        assertThat(contracts.detail(paid.id(),owner).status()).isEqualTo("ACTIVE");
        jdbc.update("UPDATE lease_contract SET end_date=? WHERE id=?",java.sql.Date.valueOf(today),paid.id());
        rents.endDue(paid.id());rents.endDue(paid.id());
        assertThat(contracts.detail(paid.id(),owner).status()).isEqualTo("ENDED");assertThat(leases.detail(paid.intentId(),owner).status()).isEqualTo("ENDED");
        assertThat(bookings.availability(property).getFirst().status()).isEqualTo("AVAILABLE");
        assertThat(count("SELECT COUNT(*) FROM rent_bill WHERE contract_id=?",paid.id())).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE bill_id=?",paid.bills().getFirst().id())).isOne();
    }

    /** 同一事件的标题保留原意，只有该租客可读取关联记录；首期抵扣发生变化时拒绝过时确认。 */
    @Test void businessLettersKeepTheirEventAndResolveOnlyTheRecipientsCurrentRecord(){
        Contract invited=invite(arrived(true),3,1,100000);
        var before=inbox.inbox(tenant,1,50,true);
        var invitation=before.items().stream().filter(n->n.title().equals("收到租赁合同签署邀请")).findFirst().orElseThrow();
        assertThat(invitation.intro()).isEqualTo("您有来自【合同测试房源】的合同签署邀请");
        assertThat(inbox.detail(invitation.id(),tenant).contract().id()).isEqualTo(invited.id());
        assertThat(before.total()).isEqualTo(before.unreadTotal());
        jdbc.update("UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE id=?",invitation.id());
        assertThat(inbox.inbox(tenant,1,1,true).total()).isEqualTo(before.total()-1);
        assertThat(inbox.inbox(tenant,1,1,false).total()).isEqualTo(before.total());
        for(var actor:List.of(owner,creator)){
            var item=inbox.inbox(actor,1,50,false).items().getFirst();
            assertThat(item.workspace()).isEqualTo(actor==owner?"房东工作台":"创作者工作台");
            assertThat(item.kind()).isEqualTo("WORKSPACE");
            status(404,()->inbox.detail(item.id(),actor));
        }
        status(404,()->inbox.detail(invitation.id(),other));
        sign(invited);
        assertThat(inbox.detail(invitation.id(),tenant).contract().status()).isEqualTo("SIGNED");
        status(409,()->rents.pay(invited.bills().getFirst().id(),new Pay(UUID.randomUUID(), false),tenant));
        assertThat(inbox.detail(invitation.id(),tenant).contract().availableCreditFen()).isEqualTo(5000);
        rents.pay(invited.bills().getFirst().id(),new Pay(UUID.randomUUID(),true),tenant);
        var original=inbox.detail(invitation.id(),tenant);
        assertThat(original.notice().title()).isEqualTo(invitation.title());
        assertThat(original.contract().status()).isEqualTo("ACTIVE");
        long second=invited.bills().get(1).id();
        jdbc.update("UPDATE rent_bill SET due_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",second);
        rents.remind(second);
        var due=inbox.inbox(tenant,1,1,true).items().getFirst();
        assertThat(inbox.detail(due.id(),tenant).billId()).isEqualTo(second);
        jdbc.update("INSERT INTO notification(user_id,title,subject_type,subject_id) VALUES(?,'历史预约通知','BOOKING',?)",tenant.userId(),invited.bookingId());
        assertThat(inbox.inbox(tenant,1,1,false).items().getFirst().title()).isEqualTo("历史预约通知");
    }

    /** 房东按原报价授权，通知已读、授权和接待预留是三个独立步骤；多角色不能越过记录归属。 */
    @Test void ownerTasksAndBudgetFollowBusinessDecisionsOnly() {
        var original = promotion.offer(new PromotionContracts.Offer(unit, 2000, 100000,
                Instant.now().plus(Duration.ofDays(10)), UUID.randomUUID()), creator);
        var outsider = new BusinessActor(creator.userId(), Set.of("ROLE_CREATOR", "ROLE_OWNER", "ROLE_ADMIN"));
        assertThat(workspace.offers(outsider, "all", 1, 5).total()).isZero();
        assertThat(inbox.ownerInbox(outsider, 1, 5).notices().total()).isZero();
        status(404, () -> workspace.offer(outsider, original.id()));
        status(403, () -> workspace.overview(tenant, 0, 1, 3));
        var notice = inbox.ownerInbox(owner, 1, 1);
        assertThat(notice.unreadTotal()).isEqualTo(1);
        var entry = notice.notices().items().getFirst();
        assertThat(entry.recordId()).isEqualTo(original.id());
        assertThat(entry.kind()).isEqualTo("COOPERATION");
        jdbc.update("UPDATE notification SET read_at=UTC_TIMESTAMP(3) WHERE id=?", entry.id());
        assertThat(inbox.ownerInbox(owner, 1, 1).unreadTotal()).isZero();
        assertThat(workspace.overview(owner, 0, 1, 3).pendingOffers()).isEqualTo(1);
        assertThat(workspace.offer(owner, original.id()).quote().arrivalFeeFen()).isEqualTo(12);
        assertThat(workspace.offer(owner, original.id()).quote().dealNetFen()).isEqualTo(99400);

        demo.topUp(new TopUp("LARGE", UUID.randomUUID()), owner);
        var budget = workspace.overview(owner, 0, 1, 3).budget();
        var approved = promotion.decide(original.id(), new PromotionContracts.Decision(original.version(), true, "核对后授权"), owner);
        var after = workspace.overview(owner, 0, 1, 3);
        assertThat(after.pendingOffers()).isZero();
        assertThat(after.budget()).isEqualTo(budget);
        var post = promotion.publish(new PromotionContracts.PostInput("房东接待测试", "预约来源", List.of(publicPhoto(creator)), approved.id()), creator);
        promotion.touch(post.id(), tenant);
        var booking = created();
        assertThat(workspace.requests(owner, 1, 1).items().getFirst().arrivalFen()).isEqualTo(2000);
        status(404, () -> workspace.visit(new BusinessActor(tenant.userId(), Set.of("ROLE_OWNER")), booking.id()));
        bookings.accept(booking.id(), new Action(booking.version(), "已核对预约时间和接待地址"), owner);
        var accepted = workspace.overview(owner, 0, 1, 3);
        assertThat(accepted.pendingVisits()).isZero();
        assertThat(accepted.budget().availableFen()).isEqualTo(budget.availableFen() - 2000);
        assertThat(accepted.budget().frozenFen()).isEqualTo(budget.frozenFen() + 2000);
    }

    /** 上海零点切分日程，日期与稳定分页先过滤后计数；预约固定原房间快照，下一场只取未来已付款记录。 */
    @Test void ownerScheduleUsesShanghaiMidnightAndOriginalUnit() {
        long second = insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'ROOM_B')", property);
        String snapshot = "{\"input\":{\"title\":\"接待时的房源\",\"photoFileIds\":[45]},\"units\":["
                + "{\"id\":" + second + ",\"name\":\"北卧\",\"monthlyRentFen\":100000},"
                + "{\"id\":" + unit + ",\"name\":\"南卧\",\"area\":22,\"monthlyRentFen\":220000}]}";
        jdbc.update("UPDATE property_revision SET snapshot_json=? WHERE property_id=?", snapshot, property);
        var a = created();
        var b = bookings.create(new Create(unit, Instant.now().plus(Duration.ofHours(4)), UUID.randomUUID()), other);
        var c = bookings.create(new Create(second, Instant.now().plus(Duration.ofHours(5)), UUID.randomUUID()), tenant);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        var midnight = today.plusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant();
        arrive(a);
        bookings.pay(bookings.accept(b.id(), new Action(b.version(), "核对次日的接待时间"), owner).id(), other);
        bookings.pay(bookings.accept(c.id(), new Action(c.version(), "核对次日的接待时间"), owner).id(), tenant);
        jdbc.update("UPDATE booking SET starts_at=? WHERE id=?", java.sql.Timestamp.from(midnight.minusMillis(1)), a.id());
        jdbc.update("UPDATE booking SET starts_at=? WHERE id IN (?,?)", java.sql.Timestamp.from(midnight), b.id(), c.id());
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_SET(snapshot_json,'$.input.title','更新后的房源') WHERE property_id=?", property);
        var current = workspace.overview(owner, 0, 1, 1);
        assertThat(current.today()).isEqualTo(today);
        assertThat(current.schedule().items().getFirst().id()).isEqualTo(a.id());
        assertThat(current.nextVisit().id()).isEqualTo(b.id());
        assertThat(current.nextVisit().home().title()).isEqualTo("接待时的房源");
        assertThat(current.nextVisit().home().unit()).isEqualTo("南卧");
        assertThat(current.nextVisit().home().rentFen()).isEqualTo(220000);
        assertThat(current.nextVisit().home().photoId()).isEqualTo(45);
        assertThat(current.homes().getFirst().title()).isEqualTo("更新后的房源");
        assertThat(current.homes().getFirst().rentFen()).isEqualTo(100000);
        var tomorrow = workspace.overview(owner, 1, 2, 1);
        assertThat(tomorrow.schedule().total()).isEqualTo(2);
        assertThat(tomorrow.schedule().items().getFirst().id()).isEqualTo(c.id());
        status(400, () -> workspace.overview(owner, 2, 1, 3));
    }

    /** 已到期报价筛选发生在计数和分页前；存储的待审状态不会在只读查询中被改写。 */
    @Test void ownerOfferFiltersCountActiveDeadlinesBeforePaging() {
        var first = promotion.offer(new PromotionContracts.Offer(unit, 2000, 0, Instant.now().plus(Duration.ofDays(1)), UUID.randomUUID()), creator);
        var second = promotion.offer(new PromotionContracts.Offer(unit, 3000, 0, Instant.now().plus(Duration.ofDays(2)), UUID.randomUUID()), user("CREATOR"));
        jdbc.update("UPDATE cooperation SET expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?", second.id());
        assertThat(workspace.offers(owner, "all", 2, 1).total()).isEqualTo(2);
        assertThat(workspace.offers(owner, "PENDING", 1, 1).items().getFirst().quote().id()).isEqualTo(first.id());
        assertThat(workspace.overview(owner, 0, 1, 3).pendingOffers()).isEqualTo(1);
        assertThat(workspace.offers(owner, "EXPIRED", 1, 1).items().getFirst().quote().status()).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("SELECT status FROM cooperation WHERE id=?", String.class, second.id())).isEqualTo("PENDING");
    }

    /** 从房东工作台打开预约、意向、合同与奖励时，兼任管理员的租客也无法以出租方身份取得详情。 */
    @Test void ownerRecordLinksEnforceTheOwnersParticipation() {
        var arrived = arrived(true);
        var contract = invite(arrived, 3, 1, 100000);
        var active = rents.pay(sign(contract).bills().getFirst().id(), new Pay(UUID.randomUUID()), tenant);
        long reward = rewardService.personalList(owner, "owner", 1, 5).items().getFirst().id();
        var otherRoles = new BusinessActor(tenant.userId(), Set.of("ROLE_OWNER", "ROLE_TENANT", "ROLE_ADMIN"));
        assertThat(bookings.ownerDetail(arrived.id(), owner).id()).isEqualTo(arrived.id());
        assertThat(leases.ownerDetail(active.intentId(), owner).id()).isEqualTo(active.intentId());
        assertThat(contracts.ownerDetail(active.id(), owner).bills()).hasSize(3);
        assertThat(rewardService.ownerDetail(reward, owner).bookingId()).isEqualTo(arrived.id());
        status(404, () -> bookings.ownerDetail(arrived.id(), otherRoles));
        status(404, () -> leases.ownerDetail(active.intentId(), otherRoles));
        status(404, () -> contracts.ownerDetail(active.id(), otherRoles));
        status(404, () -> rewardService.ownerDetail(reward, otherRoles));
    }

    /** 在随机库构造已经发出的券，停止发放后继续验证独立付款事务。 */
    private long ticket(BusinessActor issuer,BusinessActor holder,long threshold,long face,int days){
        String claim=UUID.randomUUID().toString();
        long campaign=insert("""
                INSERT INTO coupon_campaign(owner_user_id,name,threshold_fen,discount_fen,total,remaining,claim_start,claim_end,use_until,status,version,stopped_at)
                VALUES(?,'首租券',?,?,1,0,UTC_TIMESTAMP()-INTERVAL 5 DAY,UTC_TIMESTAMP()-INTERVAL 3 DAY,DATE_ADD(UTC_TIMESTAMP(),INTERVAL ? DAY),'STOPPED',1,UTC_TIMESTAMP()-INTERVAL 4 DAY)
                """,issuer.userId(),threshold,face,days);
        jdbc.update("INSERT INTO coupon_claim(claim_id,campaign_id,tenant_user_id,campaign_version,accepted_at,status) VALUES(?,?,?,1,UTC_TIMESTAMP()-INTERVAL 5 DAY,'PROCESSING')",claim,campaign,holder.userId());
        long id=insert("""
                INSERT INTO user_coupon(claim_id,campaign_id,tenant_user_id,owner_user_id,name,threshold_fen,discount_fen,use_until)
                SELECT ?,id,?,owner_user_id,name,threshold_fen,discount_fen,use_until FROM coupon_campaign WHERE id=?
                """,claim,holder.userId(),campaign);
        jdbc.update("UPDATE coupon_claim SET status='SUCCESS',coupon_id=? WHERE claim_id=?",id,claim);return id;
    }

    /** 错误房东、持有人、过期、门槛或金额均拒付。并发确认同一张账单只记一笔。 */
    @Test void couponPaymentValidatesIssuerHolderOriginalThresholdAndDisplayedAmount() throws Exception {
        var signed=sign(invite(arrived(false),2,1,300000));long bill=signed.bills().getFirst().id();
        long foreign=ticket(user("OWNER"),tenant,0,20000,2),borrowed=ticket(owner,other,0,20000,2),
            expired=ticket(owner,tenant,0,20000,-1),large=ticket(owner,tenant,300001,20000,2),valid=ticket(owner,tenant,300000,20000,2);
        for(long id:List.of(foreign,borrowed,expired,large)) status(409,()->rents.pay(bill,new Pay(UUID.randomUUID(),true,id,275000L),tenant));
        status(409,()->rents.pay(bill,new Pay(UUID.randomUUID(),true,valid,295000L),tenant));
        status(409,()->rents.pay(bill,new Pay(UUID.randomUUID(),true,valid,null),tenant));
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE bill_id=?",bill)).isZero();
        assertThat(count("SELECT COUNT(*) FROM user_coupon WHERE id=? AND used_at IS NOT NULL",valid)).isZero();
        var request=new Pay(UUID.randomUUID(),true,valid,275000L);
        new TransactionTemplate(transactions).executeWithoutResult(tx->{
            assertThat(rents.pay(bill,request,tenant).bills().getFirst().couponId()).isEqualTo(valid);
            tx.setRollbackOnly();
        });
        assertThat(count("SELECT COUNT(*) FROM user_coupon WHERE id=? AND used_at IS NULL",valid)).isOne();
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE bill_id=?",bill)).isZero();
        assertThat(contracts.detail(signed.id(),tenant).bills().getFirst().status()).isEqualTo("PENDING");
        assertThat(bookings.detail(signed.bookingId(),tenant).paymentStatus()).isEqualTo("PAID");
        try(var pool=Executors.newFixedThreadPool(2)){
            var gate=new CountDownLatch(1);
            var x=pool.submit(()->{gate.await();return rents.pay(bill,request,tenant);});
            var y=pool.submit(()->{gate.await();return rents.pay(bill,request,tenant);});gate.countDown();
            assertThat(x.get(15,TimeUnit.SECONDS).bills().getFirst()).isEqualTo(y.get(15,TimeUnit.SECONDS).bills().getFirst());
        }
        var receipt=contracts.detail(signed.id(),tenant).bills().getFirst();
        assertThat(receipt.amountFen()).isEqualTo(300000);assertThat(receipt.creditFen()).isEqualTo(5000);
        assertThat(receipt.couponId()).isEqualTo(valid);assertThat(receipt.couponDiscountFen()).isEqualTo(20000);
        assertThat(receipt.paidFen()).isEqualTo(275000);
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE coupon_id=?",valid)).isOne();
        status(409,()->rents.pay(signed.bills().getLast().id(),new Pay(UUID.randomUUID(),false,valid,280000L),tenant));
    }

    /** 一页两份合同、不同分期和付款状态。账单必须与单份详情一致，查询次数不能随合同数量增长。 */
    @Test void contractPagesLoadOrderedBillsPaymentsAndCreditsInThreeSelects() {
        var signed=sign(invite(arrived(false),3,1,300000));
        unit=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'SECOND')",property);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_ARRAY_APPEND(snapshot_json,'$.units',JSON_OBJECT('id',?)) WHERE property_id=?",unit,property);
        var pending=invite(arrived(false),4,3,125000);
        long coupon=ticket(owner,tenant,300000,20000,2);
        var paid=rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID(),true,coupon,275000L),tenant);
        var actor=user("ADMIN");
        var all=QueryBudget.read(jdbc,transactions,3,()->contracts.list(tenant,1,50));
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.items()).containsExactly(pending,paid);
        assertThat(all.items().getFirst().availableCreditFen()).isEqualTo(5000);
        assertThat(all.items().getFirst().bills()).extracting(Bill::amountFen).containsExactly(375000L,125000L);
        assertThat(all.items().getLast().availableCreditFen()).isZero();
        assertThat(all.items().getLast().bills()).extracting(Bill::periodNo).containsExactly(1,2,3);
        var receipt=all.items().getLast().bills().getFirst();
        assertThat(receipt.paymentId()).isPositive();
        assertThat(receipt.couponId()).isEqualTo(coupon);
        assertThat(receipt.creditFen()).isEqualTo(5000);
        assertThat(receipt.couponDiscountFen()).isEqualTo(20000);
        assertThat(receipt.paidFen()).isEqualTo(275000);
        assertThat(QueryBudget.read(jdbc,transactions,3,()->contracts.personalList(owner,"owner",1,50))).isEqualTo(all);
        assertThat(QueryBudget.read(jdbc,transactions,3,()->contracts.personalList(tenant,"tenant",2,1)).items()).containsExactly(paid);
        var one=QueryBudget.read(jdbc,transactions,3,()->contracts.reviewQueue(actor,pending.id(),"PENDING_SIGNATURE",1,50));
        assertThat(one.total()).isOne();
        assertThat(one.items()).containsExactly(pending);
        assertThat(QueryBudget.read(jdbc,transactions,2,()->contracts.reviewQueue(actor,pending.id(),"ACTIVE",1,50)).total()).isZero();
        assertThat(QueryBudget.read(jdbc,transactions,2,()->contracts.list(other,1,50)).items()).isEmpty();
        status(403,()->contracts.reviewQueue(tenant,pending.id(),"PENDING_SIGNATURE",1,50));
        status(400,()->contracts.reviewQueue(actor,pending.id(),"UNKNOWN",1,50));
    }

    /** 两张不同首期同时提交同一张券，只有实际取得券的一笔能扣款。 */
    @Test void sameCouponCannotPayTwoConcurrentFirstBills() throws Exception {
        var first=sign(invite(arrived(false),1,1,100000));
        unit=insert("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'SECOND')",property);
        jdbc.update("UPDATE property_revision SET snapshot_json=JSON_ARRAY_APPEND(snapshot_json,'$.units',JSON_OBJECT('id',?)) WHERE property_id=?",unit,property);
        var second=sign(invite(arrived(false),1,1,100000));
        long id=ticket(owner,tenant,100000,200000,2);var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var calls=new ArrayList<Future<Integer>>();
            for(var contract:List.of(first,second)) calls.add(pool.submit(()->{
                gate.await();
                try{rents.pay(contract.bills().getFirst().id(),new Pay(UUID.randomUUID(),true,id,0L),tenant);return 200;}
                catch(ResponseStatusException e){return e.getStatusCode().value();}
            }));
            gate.countDown();assertThat(List.of(calls.getFirst().get(15,TimeUnit.SECONDS),calls.getLast().get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(count("SELECT COUNT(*) FROM rent_payment WHERE coupon_id=? AND coupon_discount_fen=95000 AND paid_fen=0",id)).isOne();
    }

    /** 预约款覆盖全额时，账单仍可结清且券继续可用。 */
    @Test void fullyCreditedBillKeepsValidCoupon(){
        var signed=sign(invite(arrived(false),1,1,5000));long id=ticket(owner,tenant,0,10000,2);
        var bill=rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID(),true,id,0L),tenant).bills().getFirst();
        assertThat(bill.couponId()).isNull();assertThat(bill.couponDiscountFen()).isZero();
        assertThat(count("SELECT COUNT(*) FROM user_coupon WHERE id=? AND used_at IS NULL",id)).isOne();
    }

    /** 生成模板合同邀请。 */
    private Contract invite(Booking b,int months,int cycle,long rent){return contracts.invite(b.id(),new Invite(b.version(),LocalDate.now(ContractService.RENT_ZONE),months,cycle,rent),owner);}
    /** 租客以当前合同摘要签署。 */
    private Contract sign(Contract c){return contracts.sign(c.id(),new Sign(c.version(),c.bodySha256()),tenant);}
    /** 创建真实看房预约。 */
    private Booking created(){return bookings.create(new Create(unit,Instant.now().plus(Duration.ofHours(3)),UUID.randomUUID()),tenant);}
    /** 通过预约付款和一次性码完成实际服务层到场。 */
    private Booking arrive(Booking b){b=bookings.accept(b.id(),new Action(b.version(),"接受看房"),owner);b=bookings.pay(b.id(),tenant);jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=?",b.id());Code code=bookings.code(b.id(),tenant);return bookings.verify(b.id(),new Verify(b.version(),code.code()),owner);}
    /** 可选装入推广来源，验证独立成交奖励。 */
    private Booking arrived(boolean promoted){if(promoted){demo.topUp(new TopUp("LARGE",UUID.randomUUID()),owner);var c=promotion.offer(new PromotionContracts.Offer(unit,0,10000,Instant.now().plus(Duration.ofDays(30)),UUID.randomUUID()),creator);c=promotion.decide(c.id(),new PromotionContracts.Decision(c.version(),true,"接受推广报价"),owner);var p=promotion.publish(new PromotionContracts.PostInput("合同测试推广","测试正文",List.of(publicPhoto(creator)),c.id()),creator);promotion.touch(p.id(),tenant);}return arrive(created());}
    /** 创建属于创作者的公开图片记录，用于带图推广帖夹具。 */
    private long publicPhoto(BusinessActor actor){return insert("INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,visibility,purpose,status,sha256) VALUES(?,?,'test.png','image/png',1,'PUBLIC','PUBLIC_IMAGE','READY',?)",actor.userId(),"public/"+UUID.randomUUID()+".png","0".repeat(64));}
    /** 创建虚构账号并授予指定角色。 */
    private BusinessActor user(String role){long id=insert("INSERT INTO app_user(username,password_hash) VALUES(?,'test-only')","rent_"+UUID.randomUUID().toString().replace("-","").substring(0,20));jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,?)",id,role);return new BusinessActor(id,Set.of("ROLE_"+role));}
    /** 从数据库取得服务端签名所用用户名。 */
    private String username(BusinessActor actor){return jdbc.queryForObject("SELECT username FROM app_user WHERE id=?",String.class,actor.userId());}
    /** 统计当前场景的相关记录。 */
    private long count(String sql,Object... args){return jdbc.queryForObject(sql,Long.class,args);}
    /** 创建夹具记录并返回数据库主键。 */
    private long insert(String sql,Object... args){var holder=new org.springframework.jdbc.support.GeneratedKeyHolder();jdbc.update(c->{var p=c.prepareStatement(sql,java.sql.Statement.RETURN_GENERATED_KEYS);for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);return p;},holder);return Objects.requireNonNull(holder.getKey()).longValue();}
    /** 业务拒绝必须具有预期HTTP语义，不能用SQL故障代替权限保护。 */
    private void status(int code,org.assertj.core.api.ThrowableAssert.ThrowingCallable work){assertThatThrownBy(work).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(code));}
}
