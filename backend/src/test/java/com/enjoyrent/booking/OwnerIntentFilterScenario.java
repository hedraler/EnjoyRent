package com.enjoyrent.booking;

import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.identity.dto.RegisterRequest;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import org.springframework.jdbc.core.JdbcTemplate;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;

/** 用当前测试专属数据库构造有历史预约、跨会话聊天和无结果交集的房东工作台。 */
final class OwnerIntentFilterScenario {
    private final OrdersDesktopLiveIT app;
    private final JdbcTemplate db;
    private final String password = "Fixture!9" + UUID.randomUUID();
    private final List<Person> tenants = new ArrayList<>();
    private final List<OrdersDesktopLiveIT.Home> homes = new ArrayList<>();
    private long identity;

    /** 测试账号在数据库中使用随机登录名，页面使用公开展示名。 */
    record Person(long id, String username) {}

    /** 使用现有订单联调环境的真实服务。 */
    OwnerIntentFilterScenario(OrdersDesktopLiveIT app) { this.app=app; db=app.jdbc; }

    /** 安装并核对历史迁移，准备双方身份交错的记录，然后从浏览器登录验收。 */
    void verify() throws Exception {
        var owner = person("林青", true);
        var other = person("另一位房东", true);
        for (String name : List.of("沈女士","林女士","陈女士","周先生","许女士","何先生")) tenants.add(person(name,false));
        identity = app.insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(SHA2(UUID(),256),'测试产权人')");
        db.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?),(?,?)",owner.id,identity,other.id,identity);
        long photo=app.photograph(owner.id,"living-room.jpg",FilePurpose.PUBLIC_IMAGE);
        long bed=app.photograph(owner.id,"bedroom.jpg",FilePurpose.PUBLIC_IMAGE);
        var east = new UnitDetails("东向", "两间卧室共用客厅和卫浴。", List.of(photo),
                FacilityUse.SHARED, FacilityUse.SHARED, true, FacilityUse.SHARED);
        homes.add(app.home(owner.id, identity, "梧桐里", RentalMode.ROOM, List.of(
                new UnitInput("A", "东向次卧", new BigDecimal("16.2"), 168000, east),
                new UnitInput("B", "东向主卧", new BigDecimal("22.5"), 220000, east)), photo));
        for (String name : List.of("云栖公寓","青禾里","听雨西庭","河畔里","南园新里","桂雨里")) {
            homes.add(app.home(owner.id, identity, name, "南向一居", homes.size() % 2 == 0 ? photo : bed));
        }
        var foreign = app.home(other.id,identity,"外部房源","朝南主卧",photo);
        var quiet=homes.get(5);
        db.update("UPDATE rental_property SET status='DRAFT',published=FALSE WHERE id=?",quiet.propertyId());
        db.update("UPDATE rental_property SET published=FALSE WHERE id=?",homes.get(4).propertyId());
        long legacyBooking = booking(owner,tenants.get(0),homes.get(4),homes.get(4).unitId(),"2025-01-01 08:00:00",false);
        verifyMigration(legacyBooking,owner.id);

        long secondUnit = db.queryForObject("SELECT id FROM rental_unit WHERE property_id=? AND unit_code='B'",
                Long.class, homes.getFirst().propertyId());
        intent(owner,tenants.get(5),homes.get(3),homes.get(3).unitId(),"ENDED");
        intent(owner,tenants.get(4),homes.get(3),homes.get(3).unitId(),"CANCELLED");
        intent(owner,tenants.get(3),homes.get(2),homes.get(2).unitId(),"ENDED");
        intent(owner,tenants.get(2),homes.get(2),homes.get(2).unitId(),"REVIEW");
        intent(owner,tenants.get(0),homes.get(1),homes.get(1).unitId(),"ENDED");
        intent(owner,tenants.get(1),homes.get(0),secondUnit,"ENDED");
        long first=intent(owner,tenants.get(0),homes.getFirst(),homes.getFirst().unitId(),"DRAFT","2025-02-09 10:00:00");
        db.update("UPDATE lease_intent SET tenant_confirmed=TRUE WHERE id=?",first);
        var stranger=person("仅在其他账号有意向",false);
        intent(other,stranger,foreign,foreign.unitId(),"ENDED");
        var visitor=person("仅咨询",false);
        for (int i=0;i<4;i++) message(owner,tenants.get(i),homes.get(0).propertyId(),tenants.get(i).id,"2025-02-02 09:00:00");
        message(owner,tenants.get(0),homes.get(1).propertyId(),owner.id,"2025-02-03 09:00:00");
        long chat=db.queryForObject("SELECT id FROM conversation WHERE user_low=? AND low_scope='OWNER' AND user_high=? AND high_scope='PERSONAL'",Long.class,owner.id,tenants.get(0).id);
        long collaboration=app.insert("INSERT INTO cooperation(unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,rules_version,expires_at,request_id) VALUES(?,?,?,100,100,'1',UTC_TIMESTAMP()+INTERVAL 30 DAY,UUID())",
                homes.get(0).unitId(),owner.id,tenants.get(0).id);
        db.update("INSERT INTO conversation_context VALUES(?,'COOPERATION',?)",chat,collaboration);
        db.update("INSERT INTO consultation_message(conversation_id,sender_user_id,request_id,body,created_at,context_type,context_id) VALUES(?,?,UUID(),'合作安排','2025-04-01 08:00:00','COOPERATION',?)",chat,owner.id,collaboration);
        db.update("INSERT INTO consultation_message(conversation_id,sender_user_id,request_id,body,created_at) VALUES(?,?,UUID(),'普通闲聊','2025-04-02 08:00:00')",chat,owner.id);
        message(owner,visitor,homes.get(1).propertyId(),visitor.id,"2025-03-01 09:00:00");
        message(owner,tenants.get(5),0,tenants.get(5).id,"2025-04-01 09:00:00");
        // 同一对账号在反向房东身份下的咨询不参与当前房东的排序。
        var reversed=app.home(tenants.get(5).id,identity,"另一身份的房源","仅测试会话上下文",photo);
        message(owner,tenants.get(5),reversed.propertyId(),owner.id,"2025-05-01 09:00:00");
        long proof = app.photograph(owner.id,"interior.jpg",FilePurpose.PROPERTY_OWNERSHIP);
        runBrowser(Map.of("owner",owner,"other",other,"tenants",tenants,"homes",homes,"foreign",foreign,
                "stranger",stranger,"first",first,"proof",proof));
    }

    /** 创建可实际登录且按角色授权的账号。 */
    private Person person(String display, boolean owner) {
        String login="filters_"+UUID.randomUUID().toString().substring(0,8);
        long id=app.auth.register(new RegisterRequest(login,password)).id();
        if(owner) db.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER')",id);
        db.update("INSERT INTO user_profile(user_id,display_name,bio) VALUES(?,?,'')",id,display);
        return new Person(id,login);
    }

    /** 保存指定创建时间的测试预约，房源照片及房间来自真实版本快照。 */
    private long booking(Person owner, Person tenant, OrdersDesktopLiveIT.Home home, long unit, String time, boolean arrived) {
        return app.insert("""
                INSERT INTO booking(unit_id,property_id,owner_user_id,tenant_user_id,verified_owner_id,request_id,starts_at,
                    property_snapshot_json,created_at,status,arrived_at) SELECT ?,?,?,?,?,UUID(),?,snapshot_json,?,?,?
                FROM property_revision WHERE property_id=? AND revision_number=1
                """,unit,home.propertyId(),owner.id,tenant.id,identity,time,time,arrived ? "ARRIVED" : "REQUESTED",
                arrived ? time : null,home.propertyId());
    }

    /** 历史意向仍应包含在候选范围内。 */
    private long intent(Person owner, Person tenant, OrdersDesktopLiveIT.Home home, long unit, String status) {
        return intent(owner, tenant, home, unit, status, "2025-02-10 10:00:00");
    }

    private long intent(Person owner, Person tenant, OrdersDesktopLiveIT.Home home, long unit, String status, String visit) {
        long booking = booking(owner, tenant, home, unit, visit, true);
        boolean confirmed = status.equals("ENDED") || status.equals("REVIEW");
        return app.insert("""
                INSERT INTO lease_intent(booking_id,unit_id,tenant_user_id,owner_user_id,status,owner_confirmed,
                        tenant_confirmed,owner_evidence_json,tenant_evidence_json,deadline)
                VALUES(?,?,?,?,?,?,?,JSON_ARRAY(),JSON_ARRAY(),UTC_TIMESTAMP()+INTERVAL 1 DAY)
                """,booking,unit,tenant.id,owner.id,status,confirmed,confirmed);
    }

    /** 加入真实消息记录，覆盖双方发言及无房东身份的主页私信。 */
    private void message(Person owner, Person tenant, long property, long sender, String time) {
        long landlord = property == 0 ? 0 : db.queryForObject("SELECT owner_user_id FROM rental_property WHERE id=?",Long.class,property);
        long low = Math.min(owner.id,tenant.id), high = Math.max(owner.id,tenant.id);
        String ls = low==landlord ? "OWNER":"PERSONAL", hs = high==landlord ? "OWNER":"PERSONAL";
        db.update("INSERT INTO conversation(user_low,low_scope,user_high,high_scope) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE id=id",low,ls,high,hs);
        long c=db.queryForObject("SELECT id FROM conversation WHERE user_low=? AND low_scope=? AND user_high=? AND high_scope=?",Long.class,low,ls,high,hs);
        if(property>0) db.update("INSERT IGNORE INTO conversation_context VALUES(?,'PROPERTY',?)",c,property);
        db.update("INSERT INTO consultation_message(conversation_id,sender_user_id,request_id,body,created_at,context_type,context_id) VALUES(?,?,UUID(),'不返回给筛选接口的正文',?,?,?)",
                c,sender,time,property==0?null:"PROPERTY",property==0?null:property);
    }

    /** 把随机库恢复至迁移前结构，验证重复补充审核说明不会被历史回填当成状态变化。 */
    private void verifyMigration(long booking, long owner) throws Exception {
        assertThat(db.queryForObject("SELECT DATABASE()",String.class)).matches("enjoy_rent_wallet_test_[0-9a-f]{32}");
        db.execute("DROP TRIGGER booking_status_time_insert");
        db.execute("DROP TRIGGER booking_status_time_update");
        db.execute("ALTER TABLE booking DROP INDEX idx_booking_property_change, DROP COLUMN status_changed_at");
        db.update("UPDATE booking SET status='REVIEW' WHERE id=?",booking);
        for (int i=0; i<4;i++) {
            String action=List.of("SIMULATED_PAY","EXPLANATION","EXPLANATION","MQ_TIMEOUT_CHECK").get(i);
            db.update("INSERT INTO operation_event(actor_user_id,actor_kind,subject_type,subject_id,action,detail,created_at) VALUES(?,'USER','BOOKING',?,?,'测试',?)",
                    owner,booking,action,"2025-01-0"+(i+2)+" 08:00:00");
        }
        String migration=Files.readString(Path.of("../infra/sql/migrate_owner_intent_filters.sql")).replaceAll("(?m)^\\s*--.*$","");
        for(String part:migration.split(";")) if(!part.isBlank()) db.execute(part);
        Instant verified=db.queryForObject("SELECT status_changed_at FROM booking WHERE id=?",Timestamp.class,booking).toInstant();
        assertThat(verified).isEqualTo(Instant.parse("2025-01-03T08:00:00Z"));
        db.update("UPDATE booking SET status='REVIEW',version=version+1 WHERE id=?",booking);
        assertThat(db.queryForObject("SELECT status_changed_at FROM booking WHERE id=?",Timestamp.class,booking).toInstant()).isEqualTo(verified);
    }

    /** 将临时账号交给本机浏览器进程，退出后由现有测试环境释放资源。 */
    private void runBrowser(Map<String,Object> data) throws Exception {
        var log=OrdersDesktopLiveIT.files.resolve("owner-intents-browser.log");
        var builder=new ProcessBuilder("node","frontend-user/e2e/owner-intent-filters-live.mjs",Integer.toString(app.port))
                .directory(Path.of("..").toRealPath().toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("INTENT_FIXTURE", app.json.writeValueAsString(data));
        builder.environment().put("INTENT_TEST_PASSWORD",password);
        var process=builder.start();
        try {
            assertThat(process.waitFor(150,TimeUnit.SECONDS)).isTrue();
            String result=Files.readString(log);
            System.out.print(result);
            assertThat(process.exitValue()).as(result).isZero();
        } finally { if(process.isAlive()) process.destroyForcibly(); }
    }
}
