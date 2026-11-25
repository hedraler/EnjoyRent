package com.enjoyrent.wallet;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.*;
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
@SpringJUnitConfig(WorkflowPersistenceIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class ContractPersistenceIT {
    @Autowired ContractService contracts;
    @Autowired RentService rents;
    @Autowired BookingService bookings;
    @Autowired LeaseService leases;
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
        status(404,()->contracts.detail(contract.id(),other));assertThat(contracts.list(other,1,10).total()).isZero();
        status(404,()->contracts.sign(contract.id(),new Sign(contract.version(),contract.bodySha256()),owner));
        status(409,()->contracts.sign(contract.id(),new Sign(contract.version(),"0".repeat(64)),tenant));
        status(404,()->rents.pay(contract.bills().getFirst().id(),new Pay(UUID.randomUUID()),other));
        status(409,()->rents.pay(contract.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant));
        Contract signed=sign(contract);status(404,()->rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID()),owner));
        status(409,()->rents.pay(signed.bills().get(1).id(),new Pay(UUID.randomUUID()),tenant));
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
            assertThat(paid.bills().getFirst().creditFen()).isEqualTo(status.equals("REFUNDED")?0:5000);
            assertThat(paid.bills().getFirst().paidFen()).isEqualTo(status.equals("REFUNDED")?100000:95000);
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
        jdbc.update("UPDATE lease_contract SET start_date=DATE(UTC_TIMESTAMP())-INTERVAL 4 MONTH,end_date=DATE(UTC_TIMESTAMP())-INTERVAL 1 DAY WHERE id=?",paid.id());rents.endDue(paid.id());rents.endDue(paid.id());
        assertThat(contracts.detail(paid.id(),owner).status()).isEqualTo("ENDED");assertThat(leases.detail(paid.intentId(),owner).status()).isEqualTo("ENDED");
        assertThat(bookings.availability(property).getFirst().status()).isEqualTo("AVAILABLE");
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
