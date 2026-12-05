package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.booking.mq.BookingMq;
import com.enjoyrent.booking.mq.BookingOutbox;
import com.enjoyrent.support.notice.BookingNoticeInbox;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.*;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.Node;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;

/** 在同一条首页推广候选对应的出租单元上核对来源快照、通知与预约款。 */
final class Phase3BookingJourney {
    record Paid(long booking, long eventId, long touch, long tenant, long reservation) {}

    static Paid acceptAndPay(Node a, Node b, JdbcTemplate db, String ownerToken, String tenantToken,
                             long tenantId, long unit, long coop, long post) throws Exception {
        String touches = "SELECT COUNT(*) FROM promotion_touch WHERE tenant_user_id=? AND post_id=?";
        assertThat(count(db,touches,tenantId,post)).isZero();
        var page = b.data(b.send("/api/posts","GET",null,tenantToken),200);
        assertThat(page.path("items")).anySatisfy(card -> assertThat(card.path("id").asLong()).isEqualTo(post));
        assertThat(count(db,touches,tenantId,post)).isZero();
        b.data(b.send("/api/posts/"+post+"/touch","POST",Map.of(),tenantToken),200);
        long touch = db.queryForObject("""
                SELECT id FROM promotion_touch WHERE tenant_user_id=? AND post_id=? AND cooperation_id=? AND unit_id=?
                """,Long.class,tenantId,post,coop,unit);
        var created = b.data(b.send("/api/bookings","POST",Map.of("unitId",unit,
                "startsAt",Instant.now().plus(Duration.ofHours(4)).toString(),"requestId",UUID.randomUUID()),tenantToken),200);
        long id = created.path("id").asLong();
        var src = created.path("source");
        assertThat(created.path("unitId").asLong()).isEqualTo(unit);
        assertThat(src.path("touchId").asLong()).isEqualTo(touch);
        assertThat(src.path("postId").asLong()).isEqualTo(post);
        assertThat(src.path("cooperationId").asLong()).isEqualTo(coop);
        assertThat(src.path("arrivalFen").asLong()).isPositive();
        a.data(a.send("/api/demo/wallet/top-ups","POST",Map.of("packageCode","LARGE","requestId",UUID.randomUUID()),ownerToken),200);
        // 仅缩短本次随机库中这一笔预约，应用仍按实际入库的绝对目标时间投递。
        db.execute("CREATE TRIGGER fixture_journey_payment BEFORE UPDATE ON booking FOR EACH ROW "
                +"SET NEW.payment_deadline=IF(OLD.id="+id+" AND OLD.status='REQUESTED' AND NEW.status='ACCEPTED',"
                +"UTC_TIMESTAMP(3)+INTERVAL 12 SECOND,NEW.payment_deadline)");
        long reservation;
        try {
            var accepted = a.data(a.send("/api/bookings/"+id+"/accept","POST",
                    Map.of("version",created.path("version").asLong(),"reason","核实接待时间"),ownerToken),200);
            reservation = accepted.path("arrivalReservationId").asLong();
            assertThat(reservation).isPositive();
            var paid=b.data(b.send("/api/demo/bookings/"+id+"/pay","POST",Map.of(),tenantToken),200);
            assertThat(paid.path("status").asString()).isEqualTo("PAID");
        } finally { db.execute("DROP TRIGGER fixture_journey_payment"); }
        await().atMost(Duration.ofSeconds(45)).until(() -> count(db,"""
                SELECT COUNT(*) FROM booking_outbox o JOIN booking b ON b.id=o.booking_id
                WHERE o.booking_id=? AND o.sent AND o.accept_notice_status='SENT' AND o.deliver_at=b.payment_deadline
                """,id)==1);
        long event = db.queryForObject("SELECT accept_notice_event_id FROM booking_outbox WHERE booking_id=?",Long.class,id);
        assertThat(count(db,"SELECT COUNT(*) FROM notification WHERE event_id=?",event)).isZero();
        assertThat(count(db,"SELECT COUNT(*) FROM wallet_reservation WHERE id=? AND amount_fen=? AND business_key=?",
                reservation,src.path("arrivalFen").asLong(),"BOOKING_"+id)).isOne();
        assertThat(count(db,"SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=? AND kind='PAY' AND amount_fen=5000",id)).isOne();
        return new Paid(id,event,touch,tenantId,reservation);
    }

    static void confirmNotice(Node reader, JdbcTemplate db, Paid paid, String tenantToken) throws Exception {
        var app=reader.context.getApplicationContext();
        var outbox=app.getBean(BookingOutbox.class);
        var mq=app.getBean(BookingMq.class);
        var notice=new BookingOutbox.Task(paid.booking(),paid.eventId());
        String letters="SELECT COUNT(*) FROM notification WHERE event_id=? AND user_id=?";
        await().atMost(Duration.ofSeconds(45)).until(() -> count(db,letters,paid.eventId(),paid.tenant())==1);
        long letter=db.queryForObject("SELECT id FROM notification WHERE event_id=? AND user_id=?",Long.class,paid.eventId(),paid.tenant());
        var read=reader.data(reader.send("/api/me/business-notices/"+letter,"GET",null,tenantToken),200);
        assertThat(read.path("booking").path("id").asLong()).isEqualTo(paid.booking());
        assertThat(read.path("booking").path("status").asString()).isEqualTo("PAID");
        reader.data(reader.send("/api/notifications/"+letter+"/read","POST",null,tenantToken),200);
        String time="SELECT read_at FROM notification WHERE id=?";
        Timestamp firstRead=db.queryForObject(time,Timestamp.class,letter);
        assertThat(firstRead).isNotNull();
        var receipt=new CountDownLatch(1);
        doAnswer(call -> { call.callRealMethod(); receipt.countDown(); return null; })
                .when(app.getBean(BookingNoticeInbox.class)).receive(eq(notice.key()),any());
        mq.send(notice,outbox.load(notice));
        assertThat(receipt.await(35,TimeUnit.SECONDS)).isTrue();
        assertThat(count(db,"SELECT COUNT(*) FROM notification WHERE event_id=?",paid.eventId())).isOne();
        assertThat(db.queryForObject(time,Timestamp.class,letter)).isEqualTo(firstRead);
        String checks="SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='MQ_TIMEOUT_CHECK'";
        await().atMost(Duration.ofSeconds(40)).until(() -> count(db,checks,paid.booking())>=1);
        long before=count(db,checks,paid.booking());
        var timeout=new BookingOutbox.Task(paid.booking(),null);
        mq.send(timeout,outbox.load(timeout));
        await().atMost(Duration.ofSeconds(35)).until(() -> count(db,checks,paid.booking())>before);
        assertThat(db.queryForObject("SELECT status FROM booking WHERE id=?",String.class,paid.booking())).isEqualTo("PAID");
        assertThat(count(db,"SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=?",paid.booking())).isOne();
        assertThat(count(db,"SELECT COUNT(*) FROM wallet_reservation WHERE business_key=? AND id=? AND status='RESERVED'",
                "BOOKING_"+paid.booking(),paid.reservation())).isOne();
        assertThat(count(db,"SELECT COUNT(*) FROM wallet_transaction WHERE business_key=? AND kind='RELEASE'","BOOKING_"+paid.booking())).isZero();
        System.out.printf("PHASE3_BOOKING_JOURNEY booking=%d event=%d touch=%d hold=%d payRows=1 noticeRows=1 readAtPreserved=true timeoutChecks=%d%n",
                paid.booking(),paid.eventId(),paid.touch(),paid.reservation(),count(db,checks,paid.booking()));
    }

    private static long count(JdbcTemplate db,String sql,Object... args) {
        return db.queryForObject(sql,Long.class,args);
    }
}
