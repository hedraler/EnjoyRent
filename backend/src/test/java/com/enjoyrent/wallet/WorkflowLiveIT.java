package com.enjoyrent.wallet;

import com.enjoyrent.booking.mq.BookingMq;
import com.enjoyrent.booking.service.RewardService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import tools.jackson.databind.*;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 第一版核心业务的真实HTTP与RocketMQ验收，验证推广、预约、到场、独立奖励和真实延时关单。仅在用户明确批准后显式运行；独立数据库、Redis命名空间、MQ主题及文件目录均与业务数据隔离，结束关闭后端并清理。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(WorkflowLiveIT.Config.class) @ActiveProfiles("demo")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class WorkflowLiveIT {
    private static final String NAMESPACE="enjoy-rent:workflow-live:"+UUID.randomUUID();
    private static final Path FILES=temporaryFiles();
    @Value("${local.server.port}") int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired RewardService rewards;
    @Autowired BookingMq mq;

    /** 绑定随机隔离资源，关闭数据库补查以证明付款超时确实由Broker消费触发。 */
    @DynamicPropertySource static void environment(DynamicPropertyRegistry registry){
        String topic=System.getenv("WORKFLOW_TEST_TOPIC");if(topic==null || !topic.matches("enjoy-rent-accept-[a-f0-9]{16}"))throw new IllegalStateException("真实验收必须先显式创建本次独立DELAY主题");
        registry.add("app.auth.redis-namespace",()->NAMESPACE);registry.add("server.address",()->"127.0.0.1");registry.add("spring.datasource.password",()->"unused-isolated-source");
        registry.add("app.booking.jobs-enabled",()->"false");registry.add("app.booking.mq-enabled",()->"true");registry.add("app.booking.topic",()->topic);registry.add("app.booking.group-prefix",()->topic);
        registry.add("app.files.storage-root",()->FILES.toString());
    }

    /** 使用真实请求完成独立奖励闭环，并验证Broker关单、已付款保护和重复消息幂等。 */
    @Test void promotionBookingLeaseRewardsAndRealBrokerTimeout() throws Exception {
        try(HttpClient client=HttpClient.newHttpClient()){
            Account owner=register(client),tenant=register(client),creator=register(client),admin=register(client);
            jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER'),(?,'ADMIN')",owner.id(),admin.id());
            owner=login(client,owner);tenant=login(client,tenant);creator=login(client,creator);admin=login(client,admin);
            call(client,"POST","/api/me/creator-enrollment",Map.of("displayName","虚构创作者","bio","验收资料","agreeRules",true),creator);
            long unit=fixtureUnit(owner.id());long post=cooperate(client,unit,owner,creator);
            call(client,"POST","/api/posts/"+post+"/touch",Map.of(),tenant);
            for(String code:List.of("LARGE","MEDIUM"))call(client,"POST","/api/demo/wallet/top-ups",Map.of("packageCode",code,"requestId",UUID.randomUUID()),owner);
            JsonNode booking=create(client,unit,tenant);long id=booking.path("id").asLong();booking=call(client,"POST","/api/bookings/"+id+"/accept",action(0),owner);
            call(client,"POST","/api/demo/bookings/"+id+"/pay",Map.of("amountFen",1),tenant);booking=call(client,"POST","/api/demo/bookings/"+id+"/pay",Map.of(),tenant);
            jdbc.update("UPDATE booking SET starts_at=UTC_TIMESTAMP(3) WHERE id=?",id);
            JsonNode code=call(client,"POST","/api/bookings/"+id+"/arrival-code",Map.of(),tenant);
            booking=call(client,"POST","/api/bookings/"+id+"/verify",Map.of("version",booking.path("version").asLong(),"code",code.path("code").asString()),owner);
            assertThat(booking.path("status").asString()).isEqualTo("ARRIVED");
            call(client,"POST","/api/bookings/"+id+"/not-renting",action(booking.path("version").asLong()),tenant);
            JsonNode intent=call(client,"POST","/api/bookings/"+id+"/intent",action(booking.path("version").asLong()),owner);long intentId=intent.path("id").asLong();
            long ownerProof=upload(client,owner),tenantProof=upload(client,tenant);
            assertThat(send(client,"GET","/api/files/"+ownerProof+"/content",null,tenant).statusCode()).isEqualTo(404);
            intent=call(client,"POST","/api/intents/"+intentId+"/confirm",confirmation(intent,ownerProof),owner);
            intent=call(client,"POST","/api/intents/"+intentId+"/confirm",confirmation(intent,tenantProof),tenant);
            intent=call(client,"POST","/api/admin/intents/"+intentId+"/review",Map.of("version",intent.path("version").asLong(),"approve",true,"reason","独立核实双方合同和线下首租付款凭证"),admin);
            assertThat(intent.path("status").asString()).isEqualTo("ACTIVE");
            assertThat(call(client,"GET","/api/bookings/"+id,null,tenant).path("paymentStatus").asString()).isEqualTo("REFUNDED");
            jdbc.update("UPDATE reward_claim SET eligible_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND");
            for(JsonNode reward:call(client,"GET","/api/rewards",null,owner).path("items")){rewards.settle(reward.path("id").asLong());rewards.settle(reward.path("id").asLong());}
            assertThat(call(client,"GET","/api/wallet",null,creator).path("availableFen").asLong()).isEqualTo(101388);
            assertThat(call(client,"GET","/api/admin/wallet/reconciliation/"+owner.id(),null,admin).path("consistent").asBoolean()).isTrue();
            long secondUnit=fixtureUnit(owner.id());long secondPost=cooperate(client,secondUnit,owner,creator);Account secondTenant=login(client,register(client));
            call(client,"POST","/api/posts/"+secondPost+"/touch",Map.of(),tenant);call(client,"POST","/api/posts/"+secondPost+"/touch",Map.of(),secondTenant);
            JsonNode unpaid=create(client,secondUnit,tenant),paid=create(client,secondUnit,secondTenant);long unpaidId=unpaid.path("id").asLong(),paidId=paid.path("id").asLong();
            call(client,"POST","/api/bookings/"+unpaidId+"/accept",action(0),owner);call(client,"POST","/api/bookings/"+paidId+"/accept",action(0),owner);call(client,"POST","/api/demo/bookings/"+paidId+"/pay",Map.of(),secondTenant);
            // 仅缩短隔离测试记录的截止时间，不提供任何客户端缩短付款期限的接口。
            jdbc.update("UPDATE booking SET payment_deadline=UTC_TIMESTAMP(3)+INTERVAL 8 SECOND WHERE id IN (?,?)",unpaidId,paidId);
            jdbc.update("UPDATE booking_outbox SET deliver_at=UTC_TIMESTAMP(3)+INTERVAL 8 SECOND WHERE booking_id IN (?,?)",unpaidId,paidId);
            mq.dispatch();long until=System.nanoTime()+Duration.ofSeconds(50).toNanos();
            while(System.nanoTime()<until && !"EXPIRED".equals(jdbc.queryForObject("SELECT status FROM booking WHERE id=?",String.class,unpaidId)))Thread.sleep(250);
            assertThat(jdbc.queryForObject("SELECT status FROM booking WHERE id=?",String.class,unpaidId)).isEqualTo("EXPIRED");assertThat(jdbc.queryForObject("SELECT status FROM booking WHERE id=?",String.class,paidId)).isEqualTo("PAID");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='PAYMENT_TIMEOUT'",Long.class,unpaidId)).isEqualTo(1);
            // 再次发送同一业务消息，验证消费幂等而不手工调用关单服务。
            jdbc.update("UPDATE booking_outbox SET sent=FALSE,deliver_at=UTC_TIMESTAMP(3) WHERE booking_id=?",unpaidId);mq.dispatch();long duplicateUntil=System.nanoTime()+Duration.ofSeconds(30).toNanos();while(System.nanoTime()<duplicateUntil && jdbc.queryForObject("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='MQ_TIMEOUT_CHECK'",Long.class,unpaidId)<2)Thread.sleep(250);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=? AND action='MQ_TIMEOUT_CHECK'",Long.class,unpaidId)).isGreaterThanOrEqualTo(2);
            assertThat(call(client,"GET","/api/wallet",null,owner).path("frozenFen").asLong()).isEqualTo(2000);assertThat(call(client,"GET","/api/admin/wallet/reconciliation/"+owner.id(),null,admin).path("consistent").asBoolean()).isTrue();
            System.out.println("WORKFLOW_LIVE_HTTP_AND_REAL_MQ_VERIFIED=true PORT="+port);
        }finally{try(var keys=redis.scan(ScanOptions.scanOptions().match(NAMESPACE+":*").count(100).build())){while(keys.hasNext())redis.delete(keys.next());}}
    }
    /** 注册独立虚构账号，不记录或回显登录凭证。 */
    private Account register(HttpClient client) throws Exception {String name="live_"+UUID.randomUUID().toString().replace("-","").substring(0,16);JsonNode result=call(client,"POST","/api/auth/register",Map.of("username",name,"password","FixtureRent123!"),null,201);return new Account(result.path("id").asLong(),name,null);}
    /** 获取本测试短期凭证，只存于内存。 */
    private Account login(HttpClient client,Account actor) throws Exception {JsonNode result=call(client,"POST","/api/auth/login",Map.of("username",actor.name(),"password","FixtureRent123!"),null);return new Account(actor.id(),actor.name(),result.path("accessToken").asString());}
    /** 在已验证身份和房源能力之外建立最小产权测试夹具，身份房源审核另有完整LiveIT。 */
    private long fixtureUnit(long owner){String identity="0".repeat(64);jdbc.update("INSERT INTO verified_owner(identity_hash,legal_name) VALUES(?,'虚构产权人') ON DUPLICATE KEY UPDATE id=id",identity);long verified=jdbc.queryForObject("SELECT id FROM verified_owner WHERE identity_hash=?",Long.class,identity);jdbc.update("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(?,?) ON DUPLICATE KEY UPDATE user_id=user_id",owner,verified);jdbc.update("INSERT INTO rental_property(owner_user_id,verified_owner_id,rental_mode,address_key,status,published) VALUES(?,?,'WHOLE',?,'APPROVED',TRUE)",owner,verified,UUID.randomUUID().toString().replace("-","")+"0".repeat(32));long property=jdbc.queryForObject("SELECT MAX(id) FROM rental_property",Long.class);jdbc.update("INSERT INTO rental_unit(property_id,unit_code) VALUES(?,'WHOLE')",property);long unit=jdbc.queryForObject("SELECT id FROM rental_unit WHERE property_id=?",Long.class,property);jdbc.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(?,1,?)",property,json.writeValueAsString(Map.of("input",Map.of("title","虚构真实HTTP验收房源","address","虚构私有测试地址"),"units",List.of(Map.of("id",unit)))));return unit;}
    /** 通过真实接口报价、接受和发布带卡片的社区内容。 */
    private long cooperate(HttpClient client,long unit,Account owner,Account creator) throws Exception {JsonNode c=call(client,"POST","/api/cooperations",Map.of("unitId",unit,"arrivalFen",2000,"dealFen",100000,"expiresAt",Instant.now().plus(Duration.ofDays(30)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString(),"requestId",UUID.randomUUID()),creator);long id=c.path("id").asLong();call(client,"POST","/api/cooperations/"+id+"/decision",Map.of("version",0,"approve",true,"reason","接受独立奖励和费率快照"),owner);return call(client,"POST","/api/posts",Map.of("title","虚构验收分享","body","用于完整闭环验收的虚构推广内容","photoFileIds",List.of(),"cooperationId",id),creator).path("id").asLong();}
    /** 创建三小时后的测试预约。 */
    private JsonNode create(HttpClient client,long unit,Account actor) throws Exception {return call(client,"POST","/api/bookings",Map.of("unitId",unit,"startsAt",Instant.now().plus(Duration.ofHours(3)).truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString(),"requestId",UUID.randomUUID()),actor);}
    /** 生成带原因的版本化变更。 */
    private Map<String,Object> action(long version){return Map.of("version",version,"reason","独立随机测试库中的虚构验收操作");}
    /** 为当前意向生成本人的真实成交确认输入。 */
    private Map<String,Object> confirmation(JsonNode intent,long file){return Map.of("version",intent.path("version").asLong(),"signed",true,"firstRentPaid",true,"evidenceFileIds",List.of(file));}
    /** 通过真实multipart上传一张服务端可解码的虚构私有凭证。 */
    private long upload(HttpClient client,Account actor) throws Exception {var image=new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",bytes);String boundary="Fixture"+UUID.randomUUID().toString().replace("-","");var out=new java.io.ByteArrayOutputStream();out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\nLEASE_EVIDENCE\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"fixture.png\"\r\nContent-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));out.write(bytes.toByteArray());out.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/files")).header("Authorization","Bearer "+actor.access()).header("Content-Type","multipart/form-data; boundary="+boundary).POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();var response=client.send(request,HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(201);return json.readTree(response.body()).path("data").path("id").asLong();}
    /** 发送真实请求，不在断言错误中输出Token或完整响应体。 */
    private HttpResponse<String> send(HttpClient client,String method,String path,Object body,Account actor) throws Exception {var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15));if(actor!=null)request.header("Authorization","Bearer "+actor.access());if(body!=null)request.header("Content-Type","application/json");return client.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());}
    /** 提取成功业务数据，仅断言状态和路径，不回显敏感响应。 */
    private JsonNode call(HttpClient client,String method,String path,Object body,Account actor,int... status) throws Exception {var response=send(client,method,path,body,actor);assertThat(response.statusCode()).as("%s %s",method,path).isEqualTo(status.length==0?200:status[0]);return json.readTree(response.body()).path("data");}
    /** 申请操作系统临时文件目录，避免覆盖业务上传。 */
    private static Path temporaryFiles(){try{return Files.createTempDirectory("enjoy-rent-workflow-").toAbsolutePath().normalize();}catch(java.io.IOException e){throw new IllegalStateException(e);}}
    /** 本测试账号的内存凭证，不提供日志输出。 */
    private record Account(long id,String name,String access){}
    /** 独立真实HTTP测试资源配置。 */
    @TestConfiguration static class Config {
        /** 以正式SQL创建完整隔离库，结束销毁测试数据。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception{return new WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql","create_promotion_tables.sql","create_discovery_tables.sql","create_booking_tables.sql","extend_wallet_for_rewards.sql","create_support_tables.sql","create_contract_rent_tables.sql");}
        /** 将临时后端数据源绑定到隔离库。 */
        @Bean(destroyMethod="") DataSource dataSource(WalletTestDatabase database){return database.source();}
        /** 上下文关闭后清理已验证路径内的本次临时文件，不跟随符号链接。 */
        @Bean(destroyMethod="close") AutoCloseable filesCleanup(){return ()->{Path target=FILES.toRealPath();if(!target.getParent().equals(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()) || !target.getFileName().toString().startsWith("enjoy-rent-workflow-"))throw new IllegalStateException("拒绝清理非测试目录");try(var paths=Files.walk(target)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(path);}System.out.println("WORKFLOW_TEMP_FILES_REMOVED=true");};}
    }
}
