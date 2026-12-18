package com.enjoyrent.promotion.controller;

import com.enjoyrent.wallet.WalletTestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import tools.jackson.databind.*;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** 为创作者和管理场景提供随机端口的真实 HTTP 测试服务。各用例可建立独立账号、发布样稿，并由浏览器继续操作同一批数据。 */
@SpringBootTest(classes={com.enjoyrent.EnjoyRentApplication.class, CreatorHttpTestSupport.DatabaseConfig.class},
        webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
        "server.address=127.0.0.1", "app.booking.jobs-enabled=false", "app.booking.mq-enabled=false",
        "app.cache.property-bloom.maintenance-enabled=false", "spring.datasource.password=isolated-test", "app.business-cache.mode=DIRECT"})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
abstract class CreatorHttpTestSupport {
    private static final String PREFIX="enjoy-rent:creator-http-it:"+UUID.randomUUID();
    @TempDir static Path files;
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired StringRedisTemplate redis;
    final HttpClient http=HttpClient.newHttpClient();

    /** 为当前测试类加载完整业务结构，所有接口与持久化断言使用同一个隔离库。 */
    @TestConfiguration(proxyBeanMethods=false)
    static class DatabaseConfig {
        /** 创建本次接口测试的临时数据库，随应用上下文关闭而回收。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception {
            return new WalletTestDatabase("enjoy_rent_schema.sql");
        }
        /** 复用临时数据库管理的连接池，避免数据源被重复关闭。 */
        @Bean(destroyMethod="") DataSource dataSource(WalletTestDatabase database) { return database.source(); }
    }

    /** 注册本次服务独享的上传目录、认证材料与 Redis 命名空间。 */
    @DynamicPropertySource static void environment(DynamicPropertyRegistry env) throws Exception {
        com.enjoyrent.identity.IsolatedHttpEnvironment.configure(env,files,PREFIX);
    }
    /** 关闭当前用例的 HTTP 客户端，仅清理本轮随机前缀下的 Redis 键。 */
    @AfterEach void cleanup(){
        http.close();
        try(var keys=redis.scan(ScanOptions.scanOptions().match(PREFIX+":*").count(100).build())){
            while(keys.hasNext()) redis.delete(keys.next());
        }
    }

    /** 在测试进程内关联账号编号、登录资料与访问凭证，供不同角色发起请求。 */
    record Account(long id,String name,String password,String token) {
        /** 输出账号编号供断言定位，省略登录资料与访问凭证。 */
        @Override public String toString(){ return "Account[id="+id+"]"; }
    }
    /** 通过真实接口注册虚构账号，按需授予测试角色后登录以取得对应权限。 */
    Account account(String role) throws Exception {
        String name="app_"+UUID.randomUUID().toString().substring(0,8), password="Test!9"+UUID.randomUUID();
        var credentials=Map.of("username",name,"password",password);
        long id=body(send("POST","/api/auth/register",credentials,null),201).path("id").asLong();
        if(role!=null)db.update("INSERT INTO user_role(user_id,role) VALUES(?,?)",id,role);
        String token=body(send("POST","/api/auth/login",credentials,null),200).path("accessToken").asText();
        return new Account(id,name,password,token);
    }
    /** 向本轮回环端口发送请求，可按场景携带账号身份及 JSON 正文。 */
    HttpResponse<String> send(String method,String path,Object payload,Account user) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(10));
        if(user!=null) request.header("Authorization","Bearer "+user.token());
        if(payload!=null) request.header("Content-Type","application/json");
        request.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        return http.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
    /** 先核对预期的 HTTP 状态码，再提取统一响应中的业务数据。 */
    JsonNode body(HttpResponse<String> response,int status){
        assertThat(response.statusCode()).as("HTTP %s",response.uri().getPath()).isEqualTo(status);
        return json.readTree(response.body()).path("data");
    }
    /** 以指定作者发布带地区信息的普通帖子，返回帖子编号供审核或申请引用。 */
    long post(Account author,String title) throws Exception {
        return body(send("POST","/api/posts",Map.of("title",title,"body","帖子正文，只写自己的看房观察。","photoFileIds",List.of(),
                "province","浙江省","city","杭州市","district","西湖区"),author),200).path("id").asLong();
    }

    /** 让浏览器脚本连接当前隔离服务，核对退出状态并在超时后结束子进程。 */
    void runBrowser(String script, Map<String, String> environment) throws Exception {
        Path root = Path.of("..").toRealPath();
        Path log = files.resolve("creator-browser.log");
        var builder = new ProcessBuilder("node", "frontend-user/e2e/" + script, Integer.toString(port))
                .directory(root.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().putAll(environment);
        var child = builder.start();
        try {
            assertThat(child.waitFor(150, TimeUnit.SECONDS)).as("browser completed within timeout").isTrue();
            String output = Files.readString(log);
            System.out.print(output);
            assertThat(child.exitValue()).as("browser test output: %s", output).isZero();
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }
}
