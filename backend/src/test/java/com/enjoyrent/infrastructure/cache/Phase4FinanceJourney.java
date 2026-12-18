package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.booking.service.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.promotion.dto.PromotionContracts.*;
import com.enjoyrent.promotion.dto.PromotionContracts.Decision;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.support.SupportContracts;
import com.enjoyrent.support.SupportService;
import com.enjoyrent.wallet.dto.WalletContracts.TopUp;
import com.enjoyrent.wallet.service.WalletDemoService;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static com.enjoyrent.infrastructure.cache.Phase4HttpIT.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 验证奖励、冲正和租赁账单对跨节点工作台汇总的影响。使用实际分录与账单核对重放旧事件后的结果。 */
final class Phase4FinanceJourney {
    /** 在写入节点完成到场、结算、独立申诉、冲正及租金支付，核对另一节点的可见统计。 */
    static void verify(PropertyCacheHttpIT.Node a,PropertyCacheHttpIT.Node b,JdbcTemplate db,String ownerToken,String creatorToken) throws Exception {
        var app=a.context.getApplicationContext();
        var promo=app.getBean(PromotionService.class);
        var booking=app.getBean(BookingService.class);
        var contracts=app.getBean(ContractService.class);
        var rents=app.getBean(RentService.class);
        var rewards=app.getBean(RewardService.class);
        BusinessActor owner=actor(db,"phase1_owner","OWNER"), creator=actor(db,"phase4_reader","CREATOR");
        var login=Map.of("username","phase4_renter","password","FixtureRent123!");
        a.data(a.send("/api/auth/register","POST",login,null),201);
        BusinessActor tenant=actor(db,"phase4_renter","TENANT");
        db.update("INSERT INTO app_user(username,password_hash) VALUES('phase4_review','fixture')");
        db.update("INSERT INTO user_role(user_id,role) SELECT id,'ADMIN' FROM app_user WHERE username='phase4_review'");
        BusinessActor admin=actor(db,"phase4_review","ADMIN");
        app.getBean(WalletDemoService.class).topUp(new TopUp("LARGE",UUID.randomUUID()),owner);
        var offer=promo.offer(new Offer(20,2000,0,Instant.now().plusSeconds(86400),UUID.randomUUID()),creator);
        promo.decide(offer.id(),new Decision(offer.version(),true,"同意本单元推广"),owner);
        long image=file(db,creator,"PUBLIC_IMAGE","PUBLIC");
        var post=promo.publish(new PostInput("实测推广","本单元介绍",List.of(image),offer.id()),creator);
        promo.touch(post.id(),tenant);
        var visit=booking.create(new Create(20,Instant.now().plusSeconds(14400),UUID.randomUUID()),tenant);
        booking.accept(visit.id(),new Action(visit.version(),"确认"),owner);
        visit=booking.pay(visit.id(),tenant);
        db.update("UPDATE booking SET starts_at=? WHERE id=?",java.sql.Timestamp.from(Instant.now()),visit.id());
        var arrived=booking.verify(visit.id(),new Verify(visit.version(),booking.code(visit.id(),tenant).code()),owner);
        long reward=db.queryForObject("SELECT id FROM reward_claim WHERE booking_id=?",Long.class,arrived.id());
        db.update("UPDATE reward_claim SET eligible_at=? WHERE id=?",java.sql.Timestamp.from(Instant.now().minusSeconds(2)),reward);
        rewards.settle(reward);
        String earned="REWARD_"+reward+"_NET", reversal="REVERSE_"+reward+"_NET";
        long net=db.queryForObject("SELECT amount_fen FROM wallet_transaction WHERE kind='REWARD_NET' AND business_key=?",Long.class,earned);
        assertThat(net).isPositive();
        await().atMost(Duration.ofSeconds(40)).untilAsserted(()->assertThat(net(b,creatorToken)).isEqualTo(net));
        var support=app.getBean(SupportService.class);
        var ticket=support.report(new SupportContracts.Report("REWARD",reward,"隔离场景请求运营独立复核",List.of(file(db,tenant,"LEASE_EVIDENCE","PRIVATE"))),tenant);
        support.resolve(ticket.id(),new SupportContracts.Resolve(0,"复核凭据后允许整笔奖励冲正"),admin);
        var inbox=b.context.getApplicationContext().getBean(com.enjoyrent.support.notice.BusinessNoticeService.class);
        var resolved=inbox.inbox(tenant,1,20,true).items().stream()
                .filter(n->"CASE".equals(n.kind()) && Objects.equals(n.caseId(),ticket.id())).findFirst().orElseThrow();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM business_notice_entry WHERE subject_type='CASE' AND subject_id=?",
                Long.class,ticket.id())).isOne();
        support.read(resolved.id(),tenant);
        assertThat(inbox.inbox(tenant,1,20,true).items()).noneMatch(n->resolved.id()==n.id());
        assertThat(inbox.inbox(creator,1,20,false).items()).noneMatch(n->resolved.id()==n.id());
        System.out.println("PHASE4_CASE_NOTICE transactional=true duplicate=0 crossNodeRead=true");
        rewards.reverse(reward, new com.enjoyrent.booking.dto.BookingContracts.Decision(
                rewards.ownerDetail(reward, owner).version(), true, "根据独立复核结果执行冲正"), admin);
        await().atMost(Duration.ofSeconds(40)).untilAsserted(()->assertThat(net(b,creatorToken)).isZero());
        var old=db.queryForObject("SELECT event_id FROM domain_event_outbox WHERE event_type='RewardSettled' AND aggregate_id=?",String.class,reward);
        var replay=app.getBean("creatorSummarySubscription",RocketSubscription.class);
        var body=a.json.writeValueAsBytes(new DomainOutbox.Reference(old,"RewardSettled",1));
        assertThat(replay.handler().receive(old,body)).isTrue();
        // A rebuilding subscriber can see an older event for the first time after a reversal.
        db.update("DELETE FROM workspace_event_receipt WHERE consumer='CREATOR' AND event_key=?",old);
        assertThat(replay.handler().receive(old,body)).isTrue();
        assertThat(net(b,creatorToken)).isZero();
        var entries=db.queryForList("""
                SELECT e.delta_fen FROM wallet_entry e JOIN wallet_account w ON w.id=e.account_id
                JOIN wallet_transaction t ON t.id=e.transaction_id WHERE w.owner_user_id=? AND t.business_key IN (?,?)
                ORDER BY t.id
                """,Long.class,creator.userId(),earned,reversal);
        assertThat(entries).containsExactly(net,-net);
        long ledger=entries.stream().mapToLong(Long::longValue).sum();

        var invited=contracts.invite(arrived.id(),new Invite(arrived.version(),LocalDate.now(ContractService.RENT_ZONE),3,1,100000),owner);
        var signed=contracts.sign(invited.id(),new Sign(invited.version(),invited.bodySha256()),tenant);
        var paid=rents.pay(signed.bills().getFirst().id(),new Pay(UUID.randomUUID()),tenant);
        assertThat(paid.bills().getFirst().creditFen()).isEqualTo(5000);
        var oldBill=getBillEvent(db,paid.bills().getFirst().id());
        await().atMost(Duration.ofSeconds(40)).untilAsserted(()->assertBills(b,ownerToken,2,200000));
        rents.pay(paid.bills().get(1).id(),new Pay(UUID.randomUUID()),tenant);
        await().atMost(Duration.ofSeconds(40)).untilAsserted(()->assertBills(b,ownerToken,1,100000));
        var ownerRoute=app.getBean("ownerSummarySubscription",RocketSubscription.class);
        assertThat(ownerRoute.handler().receive(oldBill,a.json.writeValueAsBytes(new DomainOutbox.Reference(oldBill,"LeaseBillingChanged",1)))).isTrue();
        assertBills(b,ownerToken,1,100000);
        assertThat(db.queryForObject("SELECT SUM(amount_fen) FROM rent_bill WHERE contract_id=? AND status='PENDING'",Long.class,paid.id())).isEqualTo(100000);
        System.out.printf("PHASE4_FINANCE rewardNet=%d reversedNet=%d remainingBills=1 remainingFen=100000 initialCreditFen=5000%n",net,ledger);
    }
    /** 通过创作者身份读取接收节点已结算的净收益。 */
    private static long net(PropertyCacheHttpIT.Node node,String token) throws Exception {
        return request(node,token,"CREATOR","GET","/api/creator/overview",null,200).path("stats").path("settledNetFen").asLong();
    }
    /** 核对接收节点向房东展示的待付账单数和应收金额。 */
    private static void assertBills(PropertyCacheHttpIT.Node node,String token,long count,long fen) throws Exception {
        var bills=request(node,token,"OWNER","GET","/api/owner/workspace/overview",null,200).path("bills");
        assertThat(bills.path("pendingCount").asLong()).isEqualTo(count);
        assertThat(bills.path("pendingFen").asLong()).isEqualTo(fen);
    }
    /** 取得指定账单最近写入发件箱的事件编号，供后续模拟旧事件重投。 */
    private static String getBillEvent(JdbcTemplate db,long bill) {
        return db.queryForObject("SELECT event_id FROM domain_event_outbox WHERE aggregate_type='RENT_BILL' AND aggregate_id=? ORDER BY id DESC LIMIT 1",String.class,bill);
    }
    /** 按隔离库用户名创建本次业务操作所需的单一角色身份。 */
    private static BusinessActor actor(JdbcTemplate db,String name,String role) {
        return new BusinessActor(db.queryForObject("SELECT id FROM app_user WHERE username=?",Long.class,name),Set.of("ROLE_"+role));
    }
    /** 为指定账号准备具有确定用途和访问范围的隔离文件记录。 */
    private static long file(JdbcTemplate db,BusinessActor actor,String purpose,String visibility) {
        String key="phase4/"+UUID.randomUUID();
        db.update("""
                INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,sha256,visibility,purpose,status)
                VALUES(?,?,'fixture.png','image/png',1,REPEAT('1',64),?,?,'READY')
                """,actor.userId(),key,visibility,purpose);
        return db.queryForObject("SELECT id FROM file_object WHERE storage_key=?",Long.class,key);
    }
}
