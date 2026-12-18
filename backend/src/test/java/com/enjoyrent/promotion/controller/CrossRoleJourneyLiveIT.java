package com.enjoyrent.promotion.controller;

import com.enjoyrent.booking.service.RewardService;
import com.enjoyrent.infrastructure.file.FileTestImages;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 同一批真实账号从房东首套房双审走到到场、成交、争议与结算。
 * 测试只通过数据库授予独立管理员和推进隔离库时钟；账本由正式服务写入。
 * 本类使用同步通知。真实延迟消息、重投、消费幂等由 WorkflowLiveIT 单独验收。
 */
@ActiveProfiles("demo")
class CrossRoleJourneyLiveIT extends CreatorHttpTestSupport {
    @Autowired RewardService rewards;

    /** ADMIN 账号可以独立申请其他身份，但审核自己的四类材料均须回避。 */
    @Test void administratorCannotReviewOwnIdentityHousingListingOrCreatorApplication() throws Exception {
        var applicant=account("ADMIN");
        var independent=account("ADMIN");
        verifyOwnerAndPublish(applicant,account(null),independent);
        var request=post("/api/me/creator-enrollment",Map.of("displayName","独立申请人","bio","记录看房",
                "agreeRules",true,"sampleType","DRAFT","draftBody","现场核对卧室朝向、面积及房屋周边配套情况。",
                "requestId",UUID.randomUUID()),applicant);
        String review="/api/admin/creator-applications/"+request.path("id").asLong()+"/review";
        var approve=Map.of("approve",true,"reason","核对样稿和规则");
        assertThat(send("POST",review,approve,applicant).statusCode()).isEqualTo(403);
        assertThat(get("/api/me",applicant).path("roles").toString()).doesNotContain("CREATOR");
        post(review,approve,independent);
        assertThat(get("/api/me",applicant).path("roles").toString()).contains("ADMIN","OWNER","CREATOR","TENANT");
    }

    /** 串联房东认证、推广、改约、成交和独立核查，核对结算与后续单笔冲正前后的账本。 */
    @Test
    void ownerCreatorTenantReviewerAndLedgerShareOneRealJourney() throws Exception {
        var owner=account(null);
        var tenant=account(null);
        var creator=account(null);
        var admin=account("ADMIN");
        long unit=verifyOwnerAndPublish(owner,tenant,admin);
        long post=enrollCooperateAndPublish(creator,owner,admin,unit);
        var search=get("/api/discovery/posts?sort=rentAsc&minRentFen=300000&maxRentFen=300000",tenant);
        assertThat(search.path("total").asLong()).isOne();
        assertThat(search.path("items").get(0).path("id").asLong()).isEqualTo(post);
        call("PUT","/api/posts/"+post+"/view",null,tenant);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM promotion_touch",Long.class)).isZero();
        post("/api/posts/"+post+"/touch",Map.of(),tenant);
        for(String code:List.of("LARGE","MEDIUM")) {
            var body=Map.of("packageCode",code,"requestId",UUID.randomUUID());
            assertThat(post("/api/demo/wallet/top-ups",body,owner)).isEqualTo(post("/api/demo/wallet/top-ups",body,owner));
        }
        assertThat(get("/api/wallet",owner).path("availableFen").asLong()).isEqualTo(150000);
        var arrived=bookReschedulePayAndVerify(owner,tenant,creator,unit);
        long booking=arrived.path("id").asLong();
        var intent=post("/api/bookings/"+booking+"/intent",action(arrived),owner);
        assertThat(intent.path("status").asString()).isEqualTo("DRAFT");
        assertThat(arrived.has("reviewBlocked")).isFalse();
        assertThat(intent.has("reviewBlocked")).isFalse();
        assertIndependentQueue("/api/admin/bookings?id=" + booking, admin);
        assertIndependentQueue("/api/admin/intents?id=" + intent.path("id").asLong(), admin);
        assertThat(intent.path("source").path("creatorUserId").asLong()).isEqualTo(creator.id());
        assertThat(get("/api/wallet",owner).path("frozenFen").asLong()).isEqualTo(102000);
        String intentPath="/api/intents/"+intent.path("id").asLong();
        long ownerEvidence=upload(owner,"LEASE_EVIDENCE"), tenantEvidence=upload(tenant,"LEASE_EVIDENCE");
        assertThat(send("GET","/api/files/"+ownerEvidence+"/content",null,tenant).statusCode()).isEqualTo(404);
        assertThat(send("POST",intentPath+"/confirm",confirmation(intent,ownerEvidence),tenant).statusCode()).isEqualTo(400);
        intent=post(intentPath+"/confirm",confirmation(intent,ownerEvidence),owner);
        assertThat(get(intentPath,tenant).path("ownerEvidence").isEmpty()).isTrue();
        intent=post(intentPath+"/confirm",confirmation(intent,tenantEvidence),tenant);
        assertThat(intent.path("status").asString()).isEqualTo("REVIEW");
        var review=Map.of("version",intent.path("version").asLong(),"approve",true,"reason","核实双方签约及线下首期租金凭证");
        String reviewPath="/api/admin/intents/"+intent.path("id").asLong()+"/review";
        assertThat(send("POST",reviewPath,review,owner).statusCode()).isEqualTo(403);
        assertThat(post(reviewPath,review,admin).path("status").asString()).isEqualTo("ACTIVE");
        assertThat(send("POST",reviewPath,review,admin).statusCode()).isEqualTo(409);
        assertThat(get("/api/bookings/"+booking,tenant).path("paymentStatus").asString()).isEqualTo("RENT_CREDIT");
        var deposits=get("/api/me/deposit-transactions",tenant);
        assertThat(deposits.path("total").asLong()).isEqualTo(2);
        assertThat(deposits.path("items").get(0).path("kind").asString()).isEqualTo("RENT_CREDIT");
        assertThat(get("/api/me/deposit-transactions",admin).path("total").asLong()).isZero();
        assertThat(get("/api/deposit-transactions",admin).path("total").asLong()).isEqualTo(2);
        reviewAndSettle(owner,tenant,creator,admin);
        verifyCaseInbox(post,tenant,creator,admin);
        verifyRewardReversal(owner, tenant, creator, admin, booking);
    }

    /** 结算前的旧页面不能在申诉结案后冲正。独立审核人重读并重复办理只追加一次整笔冲正。 */
    private void verifyRewardReversal(Account owner, Account tenant, Account creator, Account admin,
                                      long booking) throws Exception {
        var settled = get("/api/admin/rewards?status=SETTLED", admin).path("items");
        assertThat(settled.size()).isEqualTo(2);
        var arrival = "ARRIVAL_REWARD".equals(settled.get(0).path("kind").asString()) ? settled.get(0) : settled.get(1);
        assertThat(arrival.path("kind").asString()).isEqualTo("ARRIVAL_REWARD");
        long rewardId = arrival.path("id").asLong();
        long version = arrival.path("version").asLong();
        assertThat(version).isPositive();
        String reverse = "/api/admin/rewards/" + rewardId + "/reverse";
        String reason = "独立核查结案后进行整笔到场奖励冲正";
        var decision = Map.of("version", version, "reason", reason, "approve", true);
        assertThat(send("POST", reverse, decision, admin).statusCode()).isEqualTo(409);
        long ticket = post("/api/support-cases", Map.of("subjectType", "REWARD", "subjectId", rewardId,
                "reason", "请复核到场奖励是否符合独立结算规则",
                "evidenceFileIds", List.of(upload(tenant, "LEASE_EVIDENCE"))), tenant).path("id").asLong();
        post("/api/admin/support-cases/" + ticket + "/resolve",
                Map.of("version", 0, "resolution", "核对原始凭证后，确认本次到场奖励需要冲正"), admin);
        assertThat(send("POST", reverse, decision, owner).statusCode()).isEqualTo(403);
        assertThat(send("POST", reverse, Map.of("version", 0, "reason", reason, "approve", true), admin)
                .statusCode()).isEqualTo(409);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM reward_reversal", Long.class)).isZero();
        assertThat(get("/api/wallet", creator).path("availableFen").asLong()).isEqualTo(101388);
        post(reverse, decision, admin);
        post(reverse, decision, admin);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM reward_reversal WHERE reward_id=?", Long.class,
                rewardId)).isOne();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM wallet_transaction WHERE kind='REVERSAL'",
                Long.class)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM wallet_transaction WHERE kind='REWARD_NET'",
                Long.class)).isEqualTo(2);
        assertThat(get("/api/wallet", owner).path("availableFen").asLong()).isEqualTo(50000);
        assertThat(get("/api/wallet", creator).path("availableFen").asLong()).isEqualTo(99400);
        assertThat(db.queryForObject("SELECT available_fen FROM wallet_account WHERE account_type='PLATFORM_FEE'",
                Long.class)).isEqualTo(600);
        for (var item : get("/api/bookings/" + booking + "/rewards", tenant)) {
            boolean changed = item.path("id").asLong() == rewardId;
            assertThat(item.path("reversed").asBoolean()).isEqualTo(changed);
            assertThat(item.path("status").asString()).isEqualTo("SETTLED");
            if (changed) {
                assertThat(item.path("version").asLong()).isGreaterThan(version);
            }
        }
        for (var account : List.of(owner, creator)) {
            var check = get("/api/admin/wallet/reconciliation/" + account.id(), admin);
            assertThat(check.path("consistent").asBoolean()).isTrue();
            assertThat(check.path("globalAccountNetFen").asLong()).isZero();
        }
    }

    /** 管理队列按当前审核人返回布尔值，不能把缺少字段误认为无利益关联。 */
    private void assertIndependentQueue(String path, Account admin) throws Exception {
        var item = get(path, admin).path("items").get(0);
        assertThat(item.path("reviewBlocked").isBoolean()).as(path).isTrue();
        assertThat(item.path("reviewBlocked").booleanValue()).isFalse();
        assertThat(item.propertyNames()).doesNotContain("verifiedOwnerId", "reviewerOwnerId", "reviewerOwns");
    }

    /** 实际提交房东资料和产权凭证，核对角色授权、审核回避及房源公开权限。 */
    private long verifyOwnerAndPublish(Account owner,Account tenant,Account admin) throws Exception {
        long identity=upload(owner,"OWNER_IDENTITY"), back=upload(owner,"OWNER_IDENTITY");
        long proof=upload(owner,"PROPERTY_OWNERSHIP"), image=upload(owner,"PUBLIC_IMAGE");
        String address="虚构验收地址"+owner.id()+"号";
        var housing=Map.of("certificateFileIds",List.of(proof),"certificateNumber","虚构验收证号","propertyLocation",address);
        var form=Map.of("legalName","虚构申请人","identityFileIds",List.of(identity,back),"housing",housing,"requestId",UUID.randomUUID());
        var application=body(send("POST","/api/owner-applications",form,owner),201);
        long housingId=application.path("firstHousing").path("id").asLong();
        assertThat(application.path("firstHousing").has("reviewBlocked")).isFalse();
        assertIndependentQueue("/api/admin/housing-applications", admin);
        assertThat(body(send("POST","/api/owner-applications",form,owner),201).path("firstHousing").path("id").asLong()).isEqualTo(housingId);
        String review="/api/admin/owner-applications/"+application.path("id").asLong()+"/review";
        var identityDecision=Map.of("approve",true,"reason","核对虚构身份材料","identityNumber",String.format(Locale.ROOT,"000000%012d",owner.id()));
        assertThat(send("POST",review,identityDecision,owner).statusCode()).isEqualTo(403);
        post(review,identityDecision,admin);
        assertThat(get("/api/me",owner).path("roles").toString()).doesNotContain("OWNER");
        String housingReview="/api/admin/housing-applications/"+housingId+"/review";
        var housingDecision=Map.of("approve",true,"reason","核对产权与坐落信息");
        assertThat(send("POST",housingReview,housingDecision,owner).statusCode()).isEqualTo(403);
        post(housingReview,housingDecision,admin);
        assertThat(get("/api/me",owner).path("roles").toString()).contains("OWNER");
        for(long file:List.of(identity,back,proof)) {
            String filePath="/api/files/"+file;
            assertThat(send("GET",filePath,null,tenant).statusCode()).isEqualTo(404);
            assertThat(send("HEAD",filePath+"/content",null,null).statusCode()).isEqualTo(404);
            assertThat(send("HEAD",filePath+"/content",null,tenant).statusCode()).isEqualTo(404);
            var privateFile=send("HEAD",filePath+"/content",null,owner);
            assertThat(privateFile.statusCode()).isEqualTo(200);
            assertThat(privateFile.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
            assertThat(privateFile.headers().firstValue("Content-Disposition").orElse("")).startsWith("attachment");
            assertThat(get(filePath,admin).has("storageKey")).isFalse();
        }
        assertThat(send("GET","/api/files/"+image,null,tenant).statusCode()).isEqualTo(404);
        assertThat(send("HEAD","/api/files/"+image+"/content",null,null).statusCode()).isEqualTo(200);
        var content=Map.of("rentalMode","WHOLE","city","杭州市","district","西湖区","community","验收小区",
                "title","西湖区近地铁整租两居","description","仅供本次隔离验收的虚构房源","address",address,
                "ownershipFileId",proof,"photoFileIds",List.of(image),"units",
                List.of(Map.of("code","WHOLE","name","整套","area",60,"monthlyRentFen",300000)));
        assertThat(send("POST","/api/owner/properties",content,tenant).statusCode()).isEqualTo(403);
        var created=body(send("POST","/api/owner/properties",content,owner),201);
        assertThat(created.has("reviewBlocked")).isFalse();
        long property=created.path("id").asLong();
        assertThat(send("GET","/api/properties/"+property,null,null).statusCode()).isEqualTo(404);
        post("/api/owner/properties/"+property+"/submit",Map.of("version",0),owner);
        assertIndependentQueue("/api/admin/properties", admin);
        String listingReview="/api/admin/properties/"+property+"/review";
        var listingDecision=Map.of("version",1,"approve",true,"reason","已核对产权与房源信息");
        assertThat(send("POST",listingReview,listingDecision,owner).statusCode()).isEqualTo(403);
        post(listingReview,listingDecision,admin);
        call("PUT","/api/owner/properties/"+property+"/publication",Map.of("version",2,"published",true),owner);
        assertThat(get("/api/properties/"+property,tenant).path("address").isNull()).isTrue();
        assertThat(get("/api/properties/" + property, tenant).has("reviewBlocked")).isFalse();
        assertThat(get("/api/owner/properties", owner).path("items").get(0).has("reviewBlocked")).isFalse();
        if (get("/api/me", owner).path("roles").toString().contains("ADMIN")) {
            for (String type : List.of("housing-applications", "properties")) {
                var self = get("/api/admin/" + type + "?status=APPROVED", owner).path("items").get(0);
                assertThat(self.path("reviewBlocked").isBoolean()).isTrue();
                assertThat(self.path("reviewBlocked").booleanValue()).isTrue();
            }
        }
        return created.path("units").get(0).path("id").asLong();
    }

    /** 通过样稿审核授予创作者权限，核对报价重试及房东授权后发布推广帖。 */
    private long enrollCooperateAndPublish(Account creator,Account owner,Account admin,long unit) throws Exception {
        var application=post("/api/me/creator-enrollment",Map.of("displayName","虚构创作者","bio","记录真实看房体验",
                "agreeRules",true,"sampleType","DRAFT","draftBody","记录这套房的楼层、采光和交通条件，实地查看后再发布。",
                "requestId",UUID.randomUUID()),creator);
        assertThat(application.path("status").asString()).isEqualTo("PENDING");
        post("/api/admin/creator-applications/"+application.path("id").asLong()+"/review",
                Map.of("approve",true,"reason","已核实样稿与推广规则"),admin);
        assertThat(get("/api/me",creator).path("roles").toString()).contains("CREATOR");
        var offer=Map.of("unitId",unit,"arrivalFen",2000,"dealFen",100000,"expiresAt",Instant.now().plus(Duration.ofDays(30)),"requestId",UUID.randomUUID());
        long cooperation=post("/api/cooperations",offer,creator).path("id").asLong();
        assertThat(post("/api/cooperations",offer,creator).path("id").asLong()).isEqualTo(cooperation);
        post("/api/cooperations/"+cooperation+"/decision",Map.of("version",0,"approve",true,"reason","接受独立到场和成交奖励"),owner);
        return post("/api/creator/posts",Map.of("title","实地查看两居采光","body","实地查看客厅和卧室采光，并核对到地铁站的步行时间。",
                "photoFileIds",List.of(),"cooperationId",cooperation),creator).path("id").asLong();
    }

    /** 同一预约完成改约、幂等付款和到场核验后，核对业务来源和付款期限。 */
    private JsonNode bookReschedulePayAndVerify(Account owner,Account tenant,Account creator,long unit) throws Exception {
        var start=Instant.now().plus(Duration.ofHours(3)).truncatedTo(ChronoUnit.MILLIS);
        var create=Map.of("unitId",unit,"startsAt",start,"requestId",UUID.randomUUID());
        var booking=post("/api/bookings",create,tenant);
        long id=booking.path("id").asLong();
        assertThat(post("/api/bookings",create,tenant).path("id").asLong()).isEqualTo(id);
        String path="/api/bookings/"+id;
        var accepted=post(path+"/accept",action(booking),owner);
        assertThat(accepted.path("source").path("creatorUserId").asLong()).isEqualTo(creator.id());
        assertThat(get("/api/wallet",owner).path("frozenFen").asLong()).isEqualTo(2000);
        var proposal=post(path+"/reschedule",Map.of("version",accepted.path("version").asLong(),
                "startsAt",start.plusSeconds(3600),"reason","调整看房安排"),tenant);
        assertThat(get(path,creator).path("reschedule").isNull()).isTrue();
        var decision=Map.of("version",proposal.path("version").asLong());
        assertThat(send("POST",path+"/reschedule/accept",decision,tenant).statusCode()).isEqualTo(403);
        var agreed=post(path+"/reschedule/accept",decision,owner);
        assertThat(agreed.path("paymentDeadline")).isEqualTo(accepted.path("paymentDeadline"));
        assertThat(Instant.parse(agreed.path("startsAt").asString())).isEqualTo(start.plusSeconds(3600));
        var pay="/api/demo/bookings/"+id+"/pay";
        var paid=post(pay,Map.of("amountFen",1),tenant);
        post(pay,Map.of(),tenant);
        assertThat(paid.path("depositFen").asLong()).isEqualTo(5000);
        assertThat(get("/api/me/deposit-transactions",tenant).path("total").asLong()).isOne();
        // 仅在随机库内缩短四小时等待，仍由真实接口签发并核实一次性到场码。
        db.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=?",id);
        var code=post(path+"/arrival-code",Map.of(),tenant);
        var arrived=post(path+"/verify",Map.of("version",paid.path("version").asLong(),"code",code.path("code").asString()),owner);
        assertThat(arrived.path("status").asString()).isEqualTo("ARRIVED");
        return arrived;
    }

    /** 核对三方可读的奖励、两轮异议版本与到期结算幂等性，检查账户和平台费用平衡。 */
    private void reviewAndSettle(Account owner,Account tenant,Account creator,Account admin) throws Exception {
        var claims=get("/api/rewards?perspective=creator",creator).path("items");
        assertThat(claims.size()).isEqualTo(2);
        long disputed=claims.get(0).path("id").asLong();
        String tenantRewards = "/api/bookings/" + claims.get(0).path("bookingId").asLong() + "/rewards";
        for (var other : List.of(owner, creator, admin)) {
            assertThat(send("GET", tenantRewards, null, other).statusCode()).isEqualTo(404);
        }
        var visible = get(tenantRewards, tenant);
        assertThat(visible.size()).isEqualTo(2);
        for (var item : visible) {
            assertThat(item.propertyNames()).containsExactlyInAnyOrder("id", "bookingId", "kind", "status",
                    "eligibleAt", "reversed", "version");
        }
        post("/api/rewards/"+disputed+"/dispute",Map.of("version",0,"reason","核对本笔奖励计算规则"),owner);
        post("/api/rewards/"+disputed+"/dispute",Map.of("version",0,"reason","核对本笔奖励计算规则"),owner);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM operation_event WHERE subject_type='REWARD' AND subject_id=? AND action='DISPUTE'",
                Long.class,disputed)).isOne();
        rewards.settle(disputed);
        assertThat(get("/api/wallet",creator).path("availableFen").asLong()).isZero();
        String rewardPath = "/api/admin/rewards/" + disputed + "/review";
        var reviewItem = get("/api/admin/rewards?id=" + disputed, admin).path("items").get(0);
        assertThat(reviewItem.path("version").asLong()).isPositive();
        assertThat(reviewItem.path("reviewBlocked").asBoolean()).isFalse();
        assertThat(send("POST", rewardPath, Map.of("version", 0, "approve", false,
                "reason", "模拟过期处理单不能释放预留"), admin).statusCode()).isEqualTo(409);
        post(rewardPath, Map.of("version",reviewItem.path("version").asLong(),"approve",true,"reason","已核对原始推广快照和租赁有效性"),admin);
        var current = get(tenantRewards, tenant);
        var selected = current.get(0).path("id").asLong() == disputed ? current.get(0) : current.get(1);
        var dispute = Map.of("version", selected.path("version").asLong(), "reason", "仅复核这一项推荐奖励");
        post("/api/rewards/" + disputed + "/dispute", dispute, tenant);
        post("/api/rewards/" + disputed + "/dispute", dispute, tenant);
        var latest = get("/api/admin/rewards?id=" + disputed, admin).path("items").get(0);
        assertThat(latest.path("version").asLong()).isGreaterThan(reviewItem.path("version").asLong());
        assertThat(send("POST", rewardPath, Map.of("version", reviewItem.path("version").asLong(), "approve", false,
                "reason", "旧审核窗口不能覆盖后续异议"), admin).statusCode()).isEqualTo(409);
        for (var item : get(tenantRewards, tenant)) {
            assertThat(item.path("status").asString()).isEqualTo(item.path("id").asLong() == disputed ? "DISPUTED" : "WAITING");
        }
        assertThat(get("/api/wallet", owner).path("frozenFen").asLong()).isEqualTo(102000);
        post(rewardPath, Map.of("version", latest.path("version").asLong(), "approve", true,
                "reason", "原租客异议经重新核查后已解决"), admin);
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM reward_claim WHERE status='WAITING' AND eligible_at>=UTC_TIMESTAMP(3)+INTERVAL 47 HOUR
                """,Long.class)).isEqualTo(2);
        for(var claim:claims) {
            long id=claim.path("id").asLong();
            // 仅推进测试数据的到期时间，两次调度用于验证结算的事务幂等。
            db.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",id);
            rewards.settle(id);
            rewards.settle(id);
        }
        assertThat(get("/api/wallet",creator).path("availableFen").asLong()).isEqualTo(101388);
        assertThat(get("/api/wallet",owner).path("availableFen").asLong()).isEqualTo(48000);
        assertThat(get("/api/wallet",owner).path("frozenFen").asLong()).isZero();
        assertThat(get("/api/wallet",tenant).path("availableFen").asLong()).isZero();
        assertThat(db.queryForObject("SELECT available_fen FROM wallet_account WHERE account_type='PLATFORM_FEE'",Long.class)).isEqualTo(612);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM wallet_transaction WHERE kind='REWARD_NET'",Long.class)).isEqualTo(2);
        for(var actor:List.of(creator,owner)) {
            var account=get("/api/admin/wallet/reconciliation/"+actor.id(),admin);
            assertThat(account.path("consistent").asBoolean()).isTrue();
            assertThat(account.path("globalAccountNetFen").asLong()).isZero();
        }
    }

    /** 提交帖子工单并独立核查，再从本人收件箱核对通知归属和已读状态。 */
    private void verifyCaseInbox(long post,Account tenant,Account creator,Account admin) throws Exception {
        var report=Map.of("subjectType","POST","subjectId",post,"reason","请核实帖子中描述的看房交通条件是否准确",
                "evidenceFileIds",List.of(upload(tenant,"LEASE_EVIDENCE")));
        long id=post("/api/support-cases",report,tenant).path("id").asLong();
        assertThat(post("/api/support-cases",report,tenant).path("id").asLong()).isEqualTo(id);
        assertThat(get("/api/me/support-cases",admin).path("total").asLong()).isZero();
        assertThat(get("/api/support-cases",admin).path("total").asLong()).isOne();
        assertIndependentQueue("/api/admin/support-cases?id=" + id, admin);
        assertThat(get("/api/me/support-cases/" + id, tenant).has("reviewBlocked")).isFalse();
        post("/api/admin/support-cases/"+id+"/resolve",Map.of("version",0,"resolution","已核对原帖交通描述和相关记录"),admin);
        assertThat(get("/api/me/support-cases/"+id,tenant).path("status").asString()).isEqualTo("CLOSED");
        assertThat(send("GET","/api/me/support-cases/"+id,null,creator).statusCode()).isEqualTo(404);
        var inbox=get("/api/me/business-notices?onlyUnread=true",tenant);
        var notice=inbox.path("items").get(0);
        assertThat(notice.path("kind").asString()).isEqualTo("CASE");
        assertThat(notice.path("caseId").asLong()).isEqualTo(id);
        String read="/api/notifications/"+notice.path("id").asLong()+"/read";
        assertThat(send("POST",read,null,creator).statusCode()).isEqualTo(404);
        post(read,null,tenant);
        assertThat(get("/api/me/business-notices",tenant).path("unreadTotal").asLong()).isEqualTo(inbox.path("unreadTotal").asLong()-1);
    }

    /** 使用刚读取的业务版本构造带办理依据的操作请求。 */
    private Map<String,Object> action(JsonNode value) {
        return Map.of("version",value.path("version").asLong(),"reason","双方确认本次隔离验收操作");
    }
    /** 构造本人签约与首租确认，关联当事人上传的私有凭证。 */
    private Map<String,Object> confirmation(JsonNode value,long file) {
        return Map.of("version",value.path("version").asLong(),"signed",true,"firstRentPaid",true,"evidenceFileIds",List.of(file));
    }
    /** 以指定账号读取业务响应中的数据部分。 */
    private JsonNode get(String path,Account actor) throws Exception {
        return call("GET",path,null,actor);
    }
    /** 按业务账号提交操作，并要求接口返回成功。 */
    private JsonNode post(String path,Object payload,Account actor) throws Exception {
        return call("POST",path,payload,actor);
    }
    /** 统一校验真实 HTTP 状态并解析成功响应。 */
    private JsonNode call(String method,String path,Object payload,Account actor) throws Exception {
        return body(send(method,path,payload,actor),200);
    }
    /** 按指定业务用途上传临时 PNG，返回服务端生成的文件编号。 */
    private long upload(Account actor,String purpose) throws Exception {
        String boundary="fixture-"+UUID.randomUUID();
        var bytes=new ByteArrayOutputStream();
        bytes.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\n"+purpose
                +"\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"fixture.png\"\r\n"
                +"Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        bytes.write(FileTestImages.image("png",4,4));
        bytes.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/files"))
                .timeout(Duration.ofSeconds(15)).header("Authorization","Bearer "+actor.token())
                .header("Content-Type","multipart/form-data; boundary="+boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build();
        return body(http.send(request,HttpResponse.BodyHandlers.ofString()),201).path("id").asLong();
    }
}
