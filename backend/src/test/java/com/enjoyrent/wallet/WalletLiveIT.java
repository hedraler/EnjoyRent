package com.enjoyrent.wallet;

import com.enjoyrent.wallet.dto.WalletContracts.Purpose;
import com.enjoyrent.wallet.service.WalletLedgerService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.*;
import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 推广资金真实HTTP验收，在独立随机数据库中验证模拟充值、幂等确认、业务预留和权限。会临时启动随机本机端口后端，仅在用户明确批准后显式运行，结束关闭后端并清理测试库与认证状态。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(WalletLiveIT.Config.class) @ActiveProfiles("demo")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class WalletLiveIT {
    private static final String NAMESPACE="enjoy-rent:wallet-live:"+UUID.randomUUID();
    @Value("${local.server.port}") int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired WalletLedgerService ledger;
    @Autowired PlatformTransactionManager transactions;
    @Autowired StringRedisTemplate redis;

    /** 为临时后端绑定独立认证命名空间，数据源由隔离数据库配置单独提供。 */
    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry){
        registry.add("app.auth.redis-namespace",()->NAMESPACE);
        registry.add("server.address",()->"127.0.0.1");
        registry.add("app.booking.jobs-enabled",()->"false");
        registry.add("app.booking.mq-enabled",()->"false");
        // Boot保留DataSourceProperties配置绑定，密码实际只由隔离测试库在内存提供。
        registry.add("spring.datasource.password",()->"not-used-isolated-datasource");
    }

    /** 真实HTTP验证整数分入账、重复请求稳定、他人不可充值及确认、冻结释放随业务事务执行。 */
    @Test
    void realTopUpConfirmationReservationsAndAudit() throws Exception {
        try(HttpClient client=HttpClient.newHttpClient()){
            String ownerName="w_live_"+UUID.randomUUID().toString().replace("-","").substring(0,16);
            String otherName="w_live_"+UUID.randomUUID().toString().replace("-","").substring(0,16);
            long owner=register(client,ownerName),other=register(client,otherName);
            jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'OWNER'),(?,'ADMIN')",owner,other);
            String access=login(client,ownerName),otherAccess=login(client,otherName);
            var empty=send(client,"GET","/api/wallet",null,access);assertThat(empty.statusCode()).isEqualTo(200);assertThat(data(empty).path("accountId").isNull()).isTrue();
            assertThat(data(send(client,"GET","/api/wallet/top-up-options",null,access)).path("enabled").asBoolean()).isTrue();
            String requestId=UUID.randomUUID().toString();Map<String,Object> body=Map.of("packageCode","SMALL","requestId",requestId,"amountFen",1,"userId",other);
            var first=send(client,"POST","/api/demo/wallet/top-ups",body,access);assertThat(first.statusCode()).isEqualTo(200);
            assertThat(json.readTree(first.body()).path("code").asInt(-1)).isZero();
            assertThat(data(first).path("amountFen").asLong()).isEqualTo(10000);
            var repeated=send(client,"POST","/api/demo/wallet/top-ups",body,access);assertThat(repeated.statusCode()).isEqualTo(200);assertThat(data(repeated)).isEqualTo(data(first));
            assertThat(send(client,"POST","/api/demo/wallet/top-ups",Map.of("packageCode","LARGE","requestId",requestId),access).statusCode()).isEqualTo(409);
            assertThat(send(client,"POST","/api/demo/wallet/top-ups",body,otherAccess).statusCode()).isEqualTo(403);
            assertThat(send(client,"GET","/api/wallet/top-ups/"+requestId,null,access).statusCode()).isEqualTo(200);
            assertThat(send(client,"GET","/api/wallet/top-ups/"+requestId,null,otherAccess).statusCode()).isEqualTo(404);
            assertThat(data(send(client,"GET","/api/wallet",null,otherAccess)).path("availableFen").asLong()).isZero();
            var reservation=new TransactionTemplate(transactions).execute(state->ledger.reserve(owner,Purpose.ARRIVAL_REWARD,"http_booking_fixture",2000));
            var frozen=data(send(client,"GET","/api/wallet",null,access));assertThat(frozen.path("availableFen").asLong()).isEqualTo(8000);assertThat(frozen.path("frozenFen").asLong()).isEqualTo(2000);
            assertThat(data(send(client,"GET","/api/wallet/reservations",null,access)).path("total").asLong()).isEqualTo(1);
            assertThat(send(client,"POST","/api/wallet/reservations",Map.of("amountFen",999),access).statusCode()).isEqualTo(405);
            new TransactionTemplate(transactions).execute(state->ledger.release(owner,reservation.id(),"真实HTTP测试业务取消"));
            assertThat(data(send(client,"GET","/api/wallet",null,access)).path("availableFen").asLong()).isEqualTo(10000);
            assertThat(data(send(client,"GET","/api/wallet/transactions",null,access)).path("total").asLong()).isEqualTo(3);
            assertThat(data(send(client,"GET","/api/admin/wallet/reconciliation/"+owner,null,otherAccess)).path("consistent").asBoolean()).isTrue();
        }finally{
            try(var keys=redis.scan(ScanOptions.scanOptions().match(NAMESPACE+":*").count(100).build())){while(keys.hasNext())redis.delete(keys.next());}
        }
    }

    /** 注册虚构账号，所有数据最终随独立测试库销毁。 */
    private long register(HttpClient client,String name) throws Exception {
        var response=send(client,"POST","/api/auth/register",Map.of("username",name,"password","FixtureRent123!"),null);
        assertThat(response.statusCode()).isEqualTo(201);return data(response).path("id").asLong();
    }

    /** 获取本测试真实Access Token，不在日志或错误消息中输出凭证。 */
    private String login(HttpClient client,String name) throws Exception {
        var response=send(client,"POST","/api/auth/login",Map.of("username",name,"password","FixtureRent123!"),null);
        assertThat(response.statusCode()).isEqualTo(200);return data(response).path("accessToken").asText();
    }

    /** 发送临时后端的HTTP请求，只按需提交JSON和Bearer凭证。 */
    private HttpResponse<String> send(HttpClient client,String method,String path,Object body,String access) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
        if(access!=null)request.header("Authorization","Bearer "+access);if(body!=null)request.header("Content-Type","application/json");
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return client.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }

    /** 提取统一响应的数据，不记录完整凭证响应。 */
    private JsonNode data(HttpResponse<String> response){return json.readTree(response.body()).path("data");}

    /** 真实HTTP测试的数据源配置，使用完整钱包SQL的独立库，不连接业务库写流水。 */
    @TestConfiguration
    static class Config {
        /** 上下文结束时只销毁本次随机测试库。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception{return new WalletTestDatabase();}
        /** 数据源的关闭统一交由独立库对象，服务器关闭后再清理测试库。 */
        @Bean(destroyMethod="") DataSource dataSource(WalletTestDatabase database){return database.source();}
    }
}
