package com.enjoyrent.booking;

import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.identity.dto.RegisterRequest;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;

/** 复用真实签约和预约款流程，为桌面与窄屏各创建一套独立的房东、租客和首期账单。 */
class CouponBrowserScenario {
    private final OrdersDesktopLiveIT app;
    /** 使用当前测试的随机端口与存储。 */
    CouponBrowserScenario(OrdersDesktopLiveIT app){this.app=app;}
    /** 浏览器操作后通过 MySQL 检查每笔账务和非优惠券事件边界。 */
    void verify() throws Exception {
        String password="C9!"+UUID.randomUUID();
        var fixtures=new ArrayList<Map<String,Object>>();
        for(int width:List.of(1440,390)){
            String ownerName="coupon_o_"+width,tenantName="coupon_t_"+width;
            long owner=app.auth.register(new RegisterRequest(ownerName,password)).id(),tenant=app.auth.register(new RegisterRequest(tenantName,password)).id();
            app.jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER')",owner);
            long identity=app.insert("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(SHA2(UUID(),256),'验收房东')");
            app.jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?)",owner,identity);
            var landlord=new BusinessActor(owner,Set.of("ROLE_OWNER","ROLE_TENANT"));var renter=new BusinessActor(tenant,Set.of("ROLE_TENANT"));
            long photo=app.photograph(owner,"bedroom.jpg",FilePurpose.PUBLIC_IMAGE);
            var home=app.home(owner,identity,"明月里","朝南一居",photo);
            var visit=app.arrive(home,renter,landlord);
            var contract=app.contracts.invite(visit.id(),new Invite(visit.version(),LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(1),2,1,300000),landlord);
            contract=app.contracts.sign(contract.id(),new Sign(contract.version(),contract.bodySha256()),renter);
            fixtures.add(Map.of("width",width,"owner",ownerName,"tenant",tenantName,"home",home.propertyId(),"unit",home.unitId(),"contract",contract.id(),"bill",contract.bills().getFirst().id()));
        }
        Path log=OrdersDesktopLiveIT.files.resolve("coupon-browser.log");
        var builder=new ProcessBuilder("node","frontend-user/e2e/coupons-live.mjs",String.valueOf(app.port)).directory(Path.of("..").toRealPath().toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("COUPON_FIXTURES",app.json.writeValueAsString(fixtures));builder.environment().put("COUPON_PASSWORD",password);
        var child=builder.start();
        try {
            boolean done=child.waitFor(180,TimeUnit.SECONDS);
            String output=Files.readString(log);System.out.print(output);
            assertThat(done).as("浏览器完成").isTrue();assertThat(child.exitValue()).as(output).isZero();
        } finally {if(child.isAlive()) child.destroyForcibly();}
        for(var f:fixtures) assertThat(app.jdbc.queryForObject("SELECT COUNT(*) FROM rent_payment p JOIN user_coupon u ON u.id=p.coupon_id WHERE p.bill_id=? AND p.amount_fen=300000 AND p.credit_fen=5000 AND p.coupon_discount_fen=20000 AND p.paid_fen=275000 AND u.used_at IS NOT NULL",Integer.class,f.get("bill"))).isOne();
        assertThat(app.jdbc.queryForObject("SELECT COUNT(*) FROM domain_event_outbox WHERE event_type LIKE 'COUPON%'",Integer.class)).isZero();
    }
}
