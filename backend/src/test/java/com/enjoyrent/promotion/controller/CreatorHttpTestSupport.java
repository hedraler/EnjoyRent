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
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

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

    @TestConfiguration(proxyBeanMethods=false)
    static class DatabaseConfig {
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception {
            return new WalletTestDatabase("enjoy_rent_schema.sql");
        }
        @Bean(destroyMethod="") DataSource dataSource(WalletTestDatabase database) { return database.source(); }
    }

    @DynamicPropertySource static void environment(DynamicPropertyRegistry env) throws Exception {
        var generator=KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair=generator.generateKeyPair();
        pem("public",pair.getPublic().getEncoded());
        pem("private",pair.getPrivate().getEncoded());
        Files.write(files.resolve("owner.key"),new byte[32]);
        env.add("app.auth.key-directory",files::toString);
        env.add("app.owner.identity-key-file",()->files.resolve("owner.key").toString());
        env.add("app.files.storage-root",()->files.resolve("uploads").toString());
        env.add("app.auth.redis-namespace",()->PREFIX);
        env.add("app.business-cache.redis-prefix",()->PREFIX+":cache:");
    }
    private static void pem(String type,byte[] bytes) throws Exception {
        String tag=type.toUpperCase(Locale.ROOT)+" KEY";
        Files.writeString(files.resolve("jwt-"+type+".pem"),"-----BEGIN "+tag+"-----\n"
                + Base64.getMimeEncoder().encodeToString(bytes)+"\n-----END "+tag+"-----\n");
    }
    @AfterEach void cleanup(){
        http.close();
        try(var keys=redis.scan(ScanOptions.scanOptions().match(PREFIX+":*").count(100).build())){
            while(keys.hasNext()) redis.delete(keys.next());
        }
    }

    record Account(long id,String name,String password,String token) {}
    Account account(String role) throws Exception {
        String name="app_"+UUID.randomUUID().toString().substring(0,8), password="Test!9"+UUID.randomUUID();
        var credentials=Map.of("username",name,"password",password);
        long id=body(send("POST","/api/auth/register",credentials,null),201).path("id").asLong();
        if(role!=null)db.update("INSERT INTO user_role(user_id,role) VALUES(?,?)",id,role);
        String token=body(send("POST","/api/auth/login",credentials,null),200).path("accessToken").asText();
        return new Account(id,name,password,token);
    }
    HttpResponse<String> send(String method,String path,Object payload,Account user) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(10));
        if(user!=null) request.header("Authorization","Bearer "+user.token());
        if(payload!=null) request.header("Content-Type","application/json");
        request.method(method,payload==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload)));
        return http.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
    JsonNode body(HttpResponse<String> response,int status){
        assertThat(response.statusCode()).as("HTTP %s",response.uri().getPath()).isEqualTo(status);
        return json.readTree(response.body()).path("data");
    }
    long post(Account author,String title) throws Exception {
        return body(send("POST","/api/posts",Map.of("title",title,"body","帖子正文，只写自己的看房观察。","photoFileIds",List.of(),
                "province","浙江省","city","杭州市","district","西湖区"),author),200).path("id").asLong();
    }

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
