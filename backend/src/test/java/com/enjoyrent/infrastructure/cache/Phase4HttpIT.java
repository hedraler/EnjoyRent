package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.support.event.ChatEvents;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/** 验证旧通知迁移与跨节点业务消息的一致性。通过 HTTP、WebSocket、RocketMQ 和独立数据库检查未读数、收件记录、角色权限与工作台汇总。 */
class Phase4HttpIT {
    @TempDir Path temp;
    static IsolatedPropertyTopic chat,work;
    /** 启用第四阶段异步收件和工作台汇总，关闭第三阶段订阅，隔离本轮会话与工作台事件。 */
    @ActiveProfiles("demo")
    @TestPropertySource(properties={"phase1.group=phase4","app.phase4.enabled=true","app.phase3.enabled=false",
            "app.phase3.recovery-ms=1500"})
    abstract static class Config extends NodeConfig {
        /** 为两类事件分别注册测试主题、消费组和 Redis 推送通道，让两个应用实例共享同一组业务消息。 */
        @DynamicPropertySource static void brokers(DynamicPropertyRegistry r) {
            r.add("app.phase4.topic.conversation",()->chat.topic);
            r.add("app.phase4.topic.workspace",()->work.topic);
            r.add("app.phase4.chat-inbox-group",()->chat.group("inbox"));
            r.add("app.phase4.chat-push-group",()->chat.group("push"));
            r.add("app.phase4.owner-summary-group",()->work.group("owner"));
            r.add("app.phase4.creator-summary-group",()->work.group("creator"));
            r.add("app.phase4.redis-channel",()->ROOT+"phase4:signals");
            r.add("app.booking.group-prefix",()->chat.topic);
            r.add("app.booking.namesrv",()->chat.namesrv);
        }
    }
    /** 写入和消费节点，允许测试暂停收件处理以制造消息已读快于通知入库的时序。 */
    @TestPropertySource(properties="phase1.node=phase4writer")
    static class Writer extends Config { @MockitoSpyBean ChatEvents inbox; }
    /** 关闭本节点的收件、推送及工作台消费，用另一实例生成的结果验证跨节点读取和主页统计。 */
    @TestPropertySource(properties={"phase1.node=phase4reader","app.phase4.chat-inbox-enabled=false",
            "app.phase4.chat-push-enabled=false","app.phase4.owner-summary-enabled=false","app.phase4.creator-summary-enabled=false",
            "app.phase4.home-lookup-report-enabled=true"})
    static class Reader extends Config {}
    /** 模拟升级前未启用异步收件的应用，生成用于迁移比对的历史通知与已读记录。 */
    @ActiveProfiles("demo")
    @TestPropertySource(properties={"phase1.node=phase4legacy","phase1.group=phase4","app.phase3.enabled=false","app.phase4.enabled=false"})
    static class Legacy extends NodeConfig {}

    /** 比较迁移前后的收件箱和已读状态，核对两台应用间的聊天、预约、资金汇总，以及合同摘要重建结果。 */
    @Test void twoNodesShareMessagesReceiptsAndSummaries() throws Exception {
        files=temp;
        var pair=KeyPairGenerator.getInstance("RSA").generateKeyPair();
        pem("private",pair.getPrivate().getEncoded()); pem("public",pair.getPublic().getEncoded());
        Files.write(temp.resolve("owner.key"),new byte[32]);
        try(var db=new WalletTestDatabase("extend_wallet_for_rewards.sql","enjoy_rent_schema.sql","migrate_phase3_outbox.sql");
            var messages=new IsolatedPropertyTopic("NORMAL","push","inbox");
            var summaries=new IsolatedPropertyTopic("NORMAL","owner","creator")) {
            database=db; chat=messages; work=summaries;
            var sql=new JdbcTemplate(db.source());
            System.out.println("PHASE4_MYSQL_MINUS_APP_SECONDS="+(sql.queryForObject("SELECT UNIX_TIMESTAMP()",Long.class)-Instant.now().getEpochSecond()));
            String owner,tenant;
            JsonNode oldTenant,oldOwner;
            try(var legacy=new Node(Legacy.class)) {
                fixture(legacy); tenant=account(legacy,sql);
                sql.update("INSERT INTO user_role(user_id,role) SELECT id,'CREATOR' FROM app_user WHERE username='phase1_owner'");
                owner=legacy.data(legacy.send("/api/auth/login","POST",Map.of("username","phase1_owner","password","FixtureRent123!"),null),200).path("accessToken").asText();
                var visit=request(legacy,tenant,"TENANT","POST","/api/bookings",Map.of("unitId",30,"startsAt",Instant.now().plusSeconds(14400).toString(),"requestId",UUID.randomUUID()),200);
                request(legacy,owner,"OWNER","POST","/api/bookings/"+visit.path("id").asLong()+"/accept",Map.of("version",0,"reason","确认预约"),200);
                var notice=request(legacy,tenant,"TENANT","GET","/api/me/business-notices",null,200).path("items").get(0);
                request(legacy,tenant,"TENANT","POST","/api/notifications/"+notice.path("id").asLong()+"/read",Map.of(),200);
                // One full page and a tail of historical notifications, with mixed read times.
                sql.update("""
                        INSERT INTO notification(user_id,title,subject_type,subject_id,created_at,read_at)
                        WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<502)
                        SELECT b.tenant_user_id,'旧版预约进度','BOOKING',b.id,b.created_at - INTERVAL 1 DAY,
                               IF(MOD(seq.n,2)=0,b.created_at,NULL)
                        FROM seq CROSS JOIN booking b WHERE b.id=?
                        """,visit.path("id").asLong());
                oldTenant=request(legacy,tenant,"TENANT","GET","/api/me/business-notices",null,200);
                oldOwner=request(legacy,owner,"OWNER","GET","/api/owner/workspace/notices",null,200);
            }
            var schema=Files.isDirectory(Path.of("infra/sql"))?Path.of("infra/sql"):Path.of("../infra/sql");
            new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                    new org.springframework.core.io.FileSystemResource(schema.resolve("migrate_phase4.sql")),
                    new org.springframework.core.io.FileSystemResource(schema.resolve("migrate_case_notices.sql"))).execute(db.source());
            try(var a=new Node(Writer.class); var b=new Node(Reader.class)) {
                try {
                    assertThat(request(a,tenant,"TENANT","GET","/api/me/business-notices",null,200)).isEqualTo(oldTenant);
                    assertThat(request(b,owner,"OWNER","GET","/api/owner/workspace/notices",null,200)).isEqualTo(oldOwner);
                    assertThat(sql.queryForObject("SELECT COUNT(*) FROM business_notice_entry WHERE title='旧版预约进度'",Long.class)).isEqualTo(502L);
                    assertThat(sql.queryForObject("SELECT COUNT(read_at) FROM business_notice_entry WHERE title='旧版预约进度'",Long.class)).isEqualTo(251L);
                    assertThat(sql.queryForObject("SELECT upper_id-last_id FROM notice_backfill_progress WHERE singleton=1",Long.class)).isZero();
                    assertThat(sql.queryForObject("""
                            SELECT COUNT(*) FROM business_notice_backfill src LEFT JOIN business_notice_entry s ON s.notice_id=src.notice_id
                            WHERE s.notice_id IS NULL OR src.audience<>s.audience OR NOT(src.read_at <=> s.read_at)
                            """,Long.class)).isZero();
                    System.out.println("PHASE4_NOTICE_BACKFILL fixture=502 read=251 missingOrDifferent=0");
                    chat(a,b,sql,tenant,owner);
                    workspaces(a,b,sql,tenant,owner);
                    Phase4FinanceJourney.verify(a,b,sql,owner,tenant);
                    var projects=sql.queryForList("SELECT * FROM owner_contract_summary ORDER BY contract_id");
                    new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.FileSystemResource(
                            schema.resolve("rebuild_phase4_workspaces.sql"))).execute(db.source());
                    assertThat(sql.queryForList("SELECT * FROM owner_contract_summary ORDER BY contract_id")).isEqualTo(projects);
                    homeLookups(b,sql);
                } finally {
                    try(var keys=a.redis.scan(ScanOptions.scanOptions().match(ROOT+"*").count(128).build())) {
                        while(keys.hasNext()) a.redis.delete(keys.next());
                    }
                }
            }
        } finally { database=null; chat=null; work=null; }
    }
    /** 分别访问有效、不存在和已停用的用户主页，核对公开响应以及三类查询计数。 */
    private void homeLookups(Node b,JdbcTemplate db) throws Exception {
        var meters=b.context.getApplicationContext().getBean(io.micrometer.core.instrument.MeterRegistry.class);
        long id=db.queryForObject("SELECT id FROM app_user WHERE username='phase4_review'",Long.class);
        long hole=db.queryForObject("SELECT MAX(id)+1000 FROM app_user",Long.class);
        double found=meters.counter("enjoyrent.user.home.lookup","result","found").count();
        double missing=meters.counter("enjoyrent.user.home.lookup","result","missing").count();
        double disabled=meters.counter("enjoyrent.user.home.lookup","result","disabled").count();
        b.data(b.send("/api/users/"+id+"/home","GET",null,null),200);
        b.data(b.send("/api/users/"+hole+"/home","GET",null,null),404);
        db.update("UPDATE app_user SET enabled=FALSE WHERE id=?",id);
        b.data(b.send("/api/users/"+id+"/home","GET",null,null),404);
        assertThat(meters.counter("enjoyrent.user.home.lookup","result","found").count()-found).isOne();
        assertThat(meters.counter("enjoyrent.user.home.lookup","result","missing").count()-missing).isOne();
        assertThat(meters.counter("enjoyrent.user.home.lookup","result","disabled").count()-disabled).isOne();
        b.context.getApplicationContext().getBean(com.enjoyrent.support.profile.UserHomeLookupReport.class).report();
        System.out.println("PHASE4_HOME_FIXTURE found=1 missing=1 disabled=1");
    }
    /** 注册测试租客并授予创作者身份，再次登录以验证多个工作台的权限边界。 */
    private String account(Node a,JdbcTemplate db) throws Exception {
        var login=Map.of("username","phase4_reader","password","FixtureRent123!");
        long user=a.data(a.send("/api/auth/register","POST",login,null),201).path("id").asLong();
        db.update("INSERT INTO user_role(user_id,role) VALUES(?,'CREATOR')",user);
        return a.data(a.send("/api/auth/login","POST",login,null),200).path("accessToken").asText();
    }
    /** 在指定节点以选定工作台身份发起 HTTP 请求，核对状态码后返回业务数据。 */
    static JsonNode request(Node n,String token,String scope,String method,String path,Object body,int status) throws Exception {
        var req=HttpRequest.newBuilder(URI.create(n.base+path)).header("Authorization","Bearer "+token)
                .header("X-Chat-Workspace",scope).header("Content-Type","application/json").timeout(Duration.ofSeconds(15))
                .method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(n.json.writeValueAsString(body)));
        return n.data(n.http.send(req.build(),HttpResponse.BodyHandlers.ofString()),status);
    }
    /** 验证事务回滚、跨节点推送、先读后收件及分享重试，并核对角色撤回、订阅恢复和退出后的连接行为。 */
    private void chat(Node a,Node b,JdbcTemplate db,String tenant,String owner) throws Exception {
        var pause=new CountDownLatch(1);
        doAnswer(call->{if(!pause.await(40,TimeUnit.SECONDS)) throw new AssertionError("inbox pause timed out");return call.callRealMethod();})
                .when(a.context.getApplicationContext().getBean(ChatEvents.class)).receive(any());
        long id=request(a,tenant,"PERSONAL","POST","/api/conversations",Map.of("contextType","PROPERTY","contextId",42),200).path("id").asLong();
        var app=a.context.getApplicationContext();
        long sender=db.queryForObject("SELECT id FROM app_user WHERE username='phase4_reader'",Long.class);
        UUID rolledBack=UUID.randomUUID();
        long unsaved=app.getBean(org.springframework.transaction.support.TransactionTemplate.class).execute(tx->{
            var saved=app.getBean(com.enjoyrent.support.SupportService.class).send(id,
                    new com.enjoyrent.support.SupportContracts.Send("回滚的消息",rolledBack),
                    new com.enjoyrent.common.security.BusinessActor(sender,Set.of("ROLE_TENANT")));
            tx.setRollbackOnly();
            return saved.id();
        });
        assertThat(db.queryForObject("SELECT COUNT(*) FROM consultation_message WHERE id=?",Long.class,unsaved)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM domain_event_outbox WHERE event_id=?",Long.class,"chat:message:"+unsaved)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM notification WHERE source_message_id=?",Long.class,unsaved)).isZero();
        String thread="/api/conversations/"+id+"/messages",read="/api/me/conversations/"+id+"/read";
        try(var writer=new Phase4ChatSocket(a,tenant,"CREATOR");var target=new Phase4ChatSocket(b,owner,"OWNER");
            var second=new Phase4ChatSocket(a,owner,"OWNER");var personal=new Phase4ChatSocket(b,owner,"PERSONAL");
            var creator=new Phase4ChatSocket(b,owner,"CREATOR")) {
            String uuid=UUID.randomUUID().toString();
            var command=Map.of("type","SEND_MESSAGE","conversationId",id,"requestId",uuid,"body","跨节点直接发送");
            writer.send(command);
            long mid=writer.take("MESSAGE_ACK").path("message").path("id").asLong();
            assertThat(target.take("NEW_MESSAGE").path("message").path("id").asLong()).isEqualTo(mid);
            second.take("NEW_MESSAGE");
            assertThat(request(b,owner,"OWNER","GET","/api/me/unread-counts",null,200).path("messages").asLong()).isOne();
            request(b,owner,"OWNER","POST",read,Map.of(),200);
            second.take("CONVERSATION_READ");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM notification WHERE source_message_id=?",Long.class,mid)).isZero();
            pause.countDown();
            var hint=personal.take("INBOX_UPDATED");
            assertThat(hint.path("message").isNull() || hint.path("message").isMissingNode()).isTrue();
            assertThat(hint.path("conversationId").isNull() || hint.path("conversationId").isMissingNode()).isTrue();
            personal.assertNoMessage();
            creator.assertNoMessage();
            request(b,owner,"CREATOR","GET",thread,null,404);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM notification WHERE source_message_id=? AND subject_type='CONVERSATION' AND read_at IS NOT NULL",Long.class,mid)).isOne();
            var list=request(b,owner,"PERSONAL","GET","/api/me/business-notices",null,200);
            request(b,owner,"CREATOR","GET","/api/me/business-notices",null,403);
            long hintId=list.path("items").get(0).path("id").asLong();
            assertThat(list.path("items").get(0).path("workspace").asText()).isEqualTo("房东工作台");
            writer.send(command);
            assertThat(writer.take("MESSAGE_ACK").path("message").path("id").asLong()).isEqualTo(mid);
            long post=db.queryForObject("SELECT id FROM app_user WHERE username='phase4_reader'",Long.class);
            db.update("INSERT INTO community_post(author_user_id,title,body,photo_ids_json,status) VALUES(?,'一期样稿','分享正文','[]','PUBLIC')",post);
            long postId=db.queryForObject("SELECT MAX(id) FROM community_post",Long.class);
            var share=Map.of("conversationIds",List.of(id),"requestId",UUID.randomUUID(),"note","分享附言");
            var sent=request(a,tenant,"CREATOR","POST","/api/posts/"+postId+"/shares",share,200);
            assertThat(request(a,tenant,"PERSONAL","POST","/api/posts/"+postId+"/shares",share,200)).isEqualTo(sent);
            Set<Long> pushed=new HashSet<>();
            for(int i=0;i<2;i++) pushed.add(target.take("NEW_MESSAGE").path("message").path("id").asLong());
            assertThat(pushed).containsExactlyInAnyOrder(sent.path("recipients").get(0).path("postMessageId").asLong(),sent.path("recipients").get(0).path("noteMessageId").asLong());
            long card=sent.path("recipients").get(0).path("postMessageId").asLong();
            request(b,owner,"OWNER","POST",read,Map.of("throughMessageId",card),200);
            assertThat(request(b,owner,"OWNER","GET","/api/me/unread-counts",null,200).path("messages").asLong()).isOne();
            request(b,owner,"PERSONAL","POST","/api/notifications/"+hintId+"/read",Map.of(),200);
            request(b,owner,"CREATOR","POST","/api/notifications/"+hintId+"/read",Map.of(),404);
            assertThat(request(b,owner,"OWNER","GET","/api/me/unread-counts",null,200).path("messages").asLong()).isOne();
            request(b,owner,"PERSONAL","GET",thread,null,404);
            var body=Map.of("requestId",UUID.randomUUID(),"body","房东回复");
            request(b,owner,"OWNER","POST",thread,body,200);
            await().atMost(Duration.ofSeconds(40)).until(()->db.queryForObject("SELECT COUNT(*) FROM notification WHERE subject_type='CONVERSATION' AND source_message_id IS NOT NULL",Long.class)==4L);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM notification WHERE subject_type='OWNER_CHAT_HINT'",Long.class)).isEqualTo(3);
            assertThat(request(b,tenant,"TENANT","GET",thread,null,200).path("total").asLong()).isEqualTo(4);
            request(b,tenant,"CREATOR","POST",read,Map.of(),200);
            assertThat(request(a,tenant,"TENANT","GET","/api/me/unread-counts",null,200).path("messages").asLong()).isZero();
            var route=a.context.getApplicationContext().getBean("chatInboxSubscription",RocketSubscription.class);
            var key="chat:message:"+mid;
            route.handler().receive(key,a.json.writeValueAsBytes(new DomainOutbox.Reference(key,ChatEvents.STORED,1)));
            assertThat(db.queryForObject("SELECT COUNT(*) FROM notification WHERE source_message_id=?",Long.class,mid)).isEqualTo(2);
            db.update("DELETE FROM user_role WHERE user_id=(SELECT id FROM app_user WHERE username='phase1_owner') AND role='OWNER'");
            request(a,tenant,"PERSONAL","POST",thread,Map.of("requestId",UUID.randomUUID(),"body","撤权后消息"),200);
            assertThat(target.take("CLOSED").path("code").asInt()).isEqualTo(4004);
            request(b,owner,"OWNER","GET",thread,null,403);
            db.update("INSERT INTO user_role(user_id,role) SELECT id,'OWNER' FROM app_user WHERE username='phase1_owner'");
            try(var reconnected=new Phase4ChatSocket(b,owner,"OWNER");var observer=new Phase4ChatSocket(a,owner,"OWNER")) {
                var history=request(b,owner,"OWNER","GET",thread,null,200);
                assertThat(history.path("total").asLong()).isEqualTo(5);
                assertThat(history.path("items").get(0).path("body").asText()).isEqualTo("撤权后消息");
                var listener=b.context.getApplicationContext().getBean("chatSubscription",org.springframework.data.redis.listener.RedisMessageListenerContainer.class);
                listener.stop();
                long missed;
                try {
                    request(a,tenant,"PERSONAL","POST",thread,Map.of("requestId",UUID.randomUUID(),"body","订阅中断期间留言"),200);
                    JsonNode visible;
                    do { visible=observer.take("NEW_MESSAGE").path("message"); } while(!"订阅中断期间留言".equals(visible.path("body").asText()));
                    missed=visible.path("id").asLong();
                    assertThat(reconnected.seen(missed)).isFalse();
                } finally { listener.start(); }
                reconnected.take("SYNC_REQUIRED");
                assertThat(request(b,owner,"OWNER","GET",thread,null,200).path("items").get(0).path("id").asLong()).isEqualTo(missed);
                var fresh=b.data(b.send("/api/auth/login","POST",Map.of("username","phase1_owner","password","FixtureRent123!"),null),200);
                try(var revoked=new Phase4ChatSocket(b,fresh.path("accessToken").asText(),"OWNER")) {
                    b.data(b.send("/api/auth/logout","POST",Map.of("refreshToken",fresh.path("refreshToken").asText()),null),200);
                    request(a,tenant,"PERSONAL","POST",thread,Map.of("requestId",UUID.randomUUID(),"body","登录撤销后留言"),200);
                    assertThat(revoked.take("CLOSED").path("code").asInt()).isEqualTo(4003);
                }
            }
        } finally { pause.countDown(); }
    }

    /** 在写入节点创建并接受预约，等待异步摘要更新，核对另一节点的房东待办数和租客通知。 */
    private void workspaces(Node a,Node b,JdbcTemplate db,String tenant,String owner) throws Exception {
        long booking=request(a,tenant,"TENANT","POST","/api/bookings",Map.of("unitId",42,"startsAt",Instant.now().plusSeconds(36000).toString(),"requestId",UUID.randomUUID()),200).path("id").asLong();
        await().atMost(Duration.ofSeconds(45)).until(()->db.queryForObject("SELECT COUNT(*) FROM owner_booking_summary WHERE booking_id=? AND status='REQUESTED'",Long.class,booking)==1L);
        assertThat(request(b,owner,"OWNER","GET","/api/owner/workspace/overview",null,200).path("pendingVisits").asLong()).isOne();
        request(a,owner,"OWNER","POST","/api/bookings/"+booking+"/accept",Map.of("version",0,"reason","接受预约"),200);
        await().atMost(Duration.ofSeconds(45)).until(()->db.queryForObject("SELECT status FROM owner_booking_summary WHERE booking_id=?",String.class,booking).equals("ACCEPTED"));
        assertThat(request(b,owner,"OWNER","GET","/api/owner/workspace/overview",null,200).path("pendingVisits").asLong()).isZero();
        assertThat(request(b,tenant,"TENANT","GET","/api/me/business-notices",null,200).path("items")).anySatisfy(n->assertThat(n.path("title").asText()).isEqualTo("看房预约已确认"));
        System.out.println("PHASE4_TWO_NODE_CHAT_AND_OWNER_BOOKING_OK");
    }
}
