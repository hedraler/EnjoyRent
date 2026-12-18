package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.QueryBudget;
import com.enjoyrent.wallet.service.WalletQueryService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/** 真实回环 HTTP、独立 MySQL 与 Redis。只对本次新建账号做状态切换，不使用演示数据或现有登录凭证。 */
@ActiveProfiles("demo")
class AdminOperationsLiveIT extends CreatorHttpTestSupport {
    @Autowired WalletQueryService wallets;
    @Autowired PlatformTransactionManager transactions;

    /** 验证管理接口区分匿名、普通账号与管理员，并按筛选条件分页返回允许展示的账号字段。 */
    @Test
    void queuesRequireAnAdministratorAndReturnOnlyTheRequestedPage() throws Exception {
        var admin = account("ADMIN");
        var first = account("CREATOR");
        var second = account("CREATOR");
        for (String path : List.of("overview", "accounts", "cooperations", "posts", "support-cases",
                "bookings", "contracts", "intents", "rewards", "wallet/"+first.id()+"/transactions")) {
            var url = "/api/admin/" + path;
            assertThat(send("GET", url, null, null).statusCode()).as(path).isEqualTo(401);
            assertThat(send("GET", url, null, first).statusCode()).as(path).isEqualTo(403);
            assertThat(send("GET", url, null, admin).statusCode()).as(path).isEqualTo(200);
        }

        String filter = "/api/admin/accounts?role=CREATOR&enabled=true&size=1&page=";
        var pageOne = get(filter+"1", admin);
        var pageTwo = get(filter+"2", admin);
        assertThat(pageOne.path("total").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(pageOne.path("items").size()).isOne();
        assertThat(pageOne.at("/items/0/id").asLong()).isEqualTo(second.id());
        assertThat(pageTwo.at("/items/0/id").asLong()).isEqualTo(first.id());
        assertThat(pageOne.at("/items/0").has("passwordHash")).isFalse();
        assertThat(pageOne.at("/items/0").has("identityNumber")).isFalse();
        assertThat(get(filter+"10000",admin).path("items").size()).isZero();
        for (String query : List.of("accounts?role=UNSUPPORTED", "accounts?id=-1", "accounts?size=51",
                "accounts?page=0", "accounts?page=10001", "cooperations?status=OTHER", "posts?cooperationId=0",
                "posts?status=OTHER", "support-cases?status=OTHER", "bookings?id=0", "rewards?status=OTHER")) {
            assertThat(send("GET","/api/admin/"+query,null,admin).statusCode()).as(query).isEqualTo(400);
        }
    }

    /** 验证两名管理员并发停用只产生一次审计，账号恢复后旧版本决定和原有登录凭证仍失效。 */
    @Test
    void concurrentDecisionsAppendOneEventAndOldSessionsStayRevokedAfterReenabling() throws Exception {
        var target = account(null);
        var admin = account("ADMIN");
        var other = account("ADMIN");
        var targetPath = "/api/admin/accounts/" + target.id() + "/status";
        var reason = "依据工单核对后切换账号状态";
        var body = Map.of("enabled",false,"revision",0,"reason",reason);
        var secondSession = body(send("POST","/api/auth/login",
                Map.of("username",target.name(),"password",target.password()),null),200);
        assertThat(send("PUT",targetPath,body,target).statusCode()).isEqualTo(403);
        for (var staff : List.of(admin,other)) {
            assertThat(send("PUT","/api/admin/accounts/"+staff.id()+"/status",body,admin).statusCode()).isEqualTo(403);
        }
        for (var broken : List.of(Map.of("enabled",false,"revision",0,"reason","   太短  "),
                Map.of("enabled",false,"reason",reason), Map.of("enabled",true,"revision",-1,"reason",reason))) {
            assertThat(send("PUT",targetPath,broken,admin).statusCode()).isEqualTo(400);
        }

        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = List.of(admin,other).stream().map(staff -> pool.submit(() -> {
                start.await();
                return send("PUT",targetPath,body,staff);
            })).toList();
            start.countDown();
            for (var result : results) {
                var reply = body(result.get(20,TimeUnit.SECONDS),200);
                assertThat(reply.path("enabled").asBoolean()).isFalse();
            }
        }
        JsonNode disabled = get("/api/admin/accounts?id="+target.id(),admin).at("/items/0");
        long revision = disabled.path("revision").asLong();
        assertThat(revision).isPositive();
        assertThat(events("ACCOUNT",target.id(),"DISABLE")).isOne();
        assertThat(send("GET","/api/me",null,target).statusCode()).isEqualTo(401);
        var enable = Map.of("enabled",true,"revision",revision,"reason",reason);
        assertThat(body(send("PUT",targetPath,enable,other),200).path("revision").asLong()).isGreaterThan(revision);
        assertThat(send("PUT",targetPath,body,admin).statusCode()).isEqualTo(409);
        assertThat(send("GET","/api/me",null,target).statusCode()).isEqualTo(401);
        assertThat(send("POST","/api/auth/refresh",Map.of("refreshToken",secondSession.path("refreshToken").asString()),null)
                .statusCode()).isEqualTo(401);
        assertThat(send("POST","/api/auth/login",Map.of("username",target.name(),"password",target.password()),null)
                .statusCode()).isEqualTo(200);
        assertThat(events("ACCOUNT",target.id(),"ENABLE")).isOne();
    }

    /** 验证隐藏帖子需要相应权限和当前版本，重复处理后只保留一条隐藏记录。 */
    @Test
    void moderationChangesOnlyTheSelectedPostAndKeepsOneAuditRecord() throws Exception {
        var admin = account("ADMIN");
        var author = account(null);
        var reader = account(null);
        long id = post(author, "城市看房观察");
        String filter = "/api/admin/posts?id="+id;
        var item = get(filter,admin).at("/items/0");
        assertThat(item.path("authorUserId").asLong()).isEqualTo(author.id());
        String path = "/api/posts/"+id+"/hide";
        var reason = "管理员逐条核对后确认存在违规内容";
        var command = Map.of("version",item.path("version").asLong(),"reason",reason);
        assertThat(send("POST",path,command,reader).statusCode()).isEqualTo(404);
        assertThat(send("POST",path,Map.of("version",99,"reason",reason),admin).statusCode()).isEqualTo(409);
        assertThat(get(filter+"&status=PUBLIC",admin).path("total").asLong()).isOne();
        for(int n=0;n<2;n++) assertThat(send("POST",path,command,admin).statusCode()).isEqualTo(200);
        assertThat(get(filter+"&status=PUBLIC",admin).path("total").asLong()).isZero();
        assertThat(get(filter+"&status=HIDDEN",admin).at("/items/0/hiddenReason").asString()).isEqualTo(reason);
        assertThat(events("POST",id,"HIDE")).isOne();
    }

    /** 核对管理员与房东看到的同一页流水，限制分录查询次数，并验证响应不暴露内部账户编号。 */
    @Test
    void walletPageBatchesEntriesAndKeepsCounterpartIdentifiersPrivate() throws Exception {
        var admin = account("ADMIN");
        var owner = account("OWNER");
        for(int i=0;i<6;i++) {
            assertThat(send("POST","/api/demo/wallet/top-ups",
                    Map.of("packageCode","SMALL","requestId",UUID.randomUUID()),owner).statusCode()).isEqualTo(200);
        }
        var actor = new BusinessActor(admin.id(),Set.of("ROLE_ADMIN"));
        var page = QueryBudget.read(db,transactions,5,()->wallets.auditTransactions(owner.id(),actor,1,5));
        assertThat(page.total()).isEqualTo(6);
        assertThat(page.items()).hasSize(5).allSatisfy(tx->assertThat(tx.entries()).hasSize(1));
        var audit = get("/api/admin/wallet/"+owner.id()+"/transactions?page=2&size=5",admin);
        var mine = get("/api/wallet/transactions?page=2&size=5",owner);
        assertThat(audit).isEqualTo(mine);
        assertThat(audit.at("/items/0/entries/0").has("accountId")).isFalse();
        assertThat(get("/api/admin/wallet/reconciliation/"+owner.id(),admin).path("consistent").asBoolean()).isTrue();
        assertThat(send("GET","/api/admin/wallet/999999999/transactions",null,admin).statusCode()).isEqualTo(404);
    }

    /** 按业务对象、编号与操作查询审计事件条数，核对重复办理是否产生额外记录。 */
    private int events(String type,long id,String action) {
        return db.queryForObject("SELECT COUNT(*) FROM operation_event WHERE subject_type=? AND subject_id=? AND action=?",
                Integer.class,type,id,action);
    }

    /** 以指定账号读取管理接口并确认成功，再返回响应中的业务数据。 */
    private JsonNode get(String path,Account actor) throws Exception {
        return body(send("GET",path,null,actor),200);
    }
}
