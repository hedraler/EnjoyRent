package com.enjoyrent.catalog;

import com.enjoyrent.infrastructure.file.FileTestImages;
import com.enjoyrent.wallet.WalletTestDatabase;
import javax.sql.DataSource;
import org.springframework.context.annotation.*;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import tools.jackson.databind.*;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/** 房东与房源的真实 HTTP 端到端验收，验证上传、审核授予角色、上架及修改下架。使用随机本机端口启动临时后端，结束后关闭并清理本次测试数据。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(OwnerCatalogLiveIT.Config.class)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class OwnerCatalogLiveIT {
    private static final String NAMESPACE="enjoy-rent:catalog-live:"+UUID.randomUUID();
    @Value("${local.server.port}") int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @TempDir static Path testFiles;
    private final List<String> usernames=new ArrayList<>();

    /** 为隔离测试后端提供临时密钥、上传目录和独立Redis命名空间。 */
    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        var generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        writeKey("jwt-private.pem", "PRIVATE KEY", pair.getPrivate().getEncoded());
        writeKey("jwt-public.pem", "PUBLIC KEY", pair.getPublic().getEncoded());
        registry.add("app.auth.key-directory", testFiles::toString);
        Path key = testFiles.resolve("identity-test.key");
        Files.write(key, new byte[32]);
        registry.add("app.owner.identity-key-file", key::toString);
        registry.add("app.files.storage-root", () -> testFiles.resolve("uploads").toString());
        registry.add("spring.datasource.password", () -> "isolated-test");
        registry.add("app.booking.jobs-enabled", () -> false);
        registry.add("app.booking.mq-enabled", () -> false);
        registry.add("app.auth.redis-namespace",()->NAMESPACE);
        registry.add("server.address",()->"127.0.0.1");
    }

    /** 保存仅用于本次临时后端的RSA测试密钥。 */
    private static void writeKey(String file, String type, byte[] bytes) throws Exception {
        Files.writeString(testFiles.resolve(file), "-----BEGIN "+type+"-----\n"+Base64.getMimeEncoder().encodeToString(bytes)+"\n-----END "+type+"-----\n");
    }

    /** 通过真实HTTP完成上传、双审、追加产权及房源发布。 */
    @Test
    void realUploadOwnerReviewPropertyPublicationAndRevision() throws Exception {
        try(HttpClient client=HttpClient.newHttpClient()){
            long owner=register(client),admin=register(client);
            jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'ADMIN')",admin);
            JsonNode ownerLogin=login(client,0),adminLogin=login(client,1);
            String ownerAccess=ownerLogin.path("accessToken").asText(),adminAccess=adminLogin.path("accessToken").asText();
            long identity=upload(client,ownerAccess,"OWNER_IDENTITY"),back=upload(client,ownerAccess,"OWNER_IDENTITY"),proof=upload(client,ownerAccess,"PROPERTY_OWNERSHIP"),photo=upload(client,ownerAccess,"PUBLIC_IMAGE");
            assertThat(send(client,"GET","/api/files/"+identity+"/content",null,null).statusCode()).isEqualTo(404);
            assertThat(send(client,"GET","/api/files/"+photo+"/content",null,null).statusCode()).isEqualTo(200);
            var privateContent=send(client,"GET","/api/files/"+identity+"/content",null,adminAccess);
            assertThat(privateContent.statusCode()).isEqualTo(200);
            assertThat(privateContent.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
            String address = "仅用于HTTP验收的虚构门牌"+owner;
            var materials = Map.of("certificateFileIds", List.of(proof), "certificateNumber", "验收虚构证号", "propertyLocation", address);
            var body = Map.of("legalName","HTTP虚构测试人","identityFileIds",List.of(identity,back),"housing",materials,"requestId",UUID.randomUUID());
            var application=send(client,"POST","/api/owner-applications",body,ownerAccess);
            long housingId = data(application).path("firstHousing").path("id").asLong();
            assertThat(data(send(client,"POST","/api/owner-applications",body,ownerAccess)).path("firstHousing").path("id").asLong()).isEqualTo(housingId);
            assertThat(application.statusCode()).isEqualTo(201);long applicationId=data(application).path("id").asLong();
            var review=send(client,"POST","/api/admin/owner-applications/"+applicationId+"/review",Map.of("approve",true,"reason","真实HTTP虚构材料核验","identityNumber",String.format(Locale.ROOT,"000000%012d",owner)),adminAccess);
            assertThat(review.statusCode()).isEqualTo(200);
            assertThat(data(send(client,"GET","/api/me",null,ownerAccess)).path("roles").toString()).doesNotContain("OWNER");
            assertThat(send(client,"GET","/api/owner/housing-applications",null,ownerAccess).statusCode()).isEqualTo(403);
            assertThat(send(client,"POST","/api/admin/housing-applications/"+housingId+"/review",Map.of("approve",true,"reason","核对产权人、证号及坐落"),adminAccess).statusCode()).isEqualTo(200);
            assertThat(data(send(client,"GET","/api/me",null,ownerAccess)).path("roles").toString()).contains("OWNER");
            register(client);
            String otherAccess = login(client,2).path("accessToken").asText();
            for (long privateFile : List.of(identity, back, proof)) {
                assertThat(send(client,"GET","/api/files/"+privateFile+"/content",null,otherAccess).statusCode()).isEqualTo(404);
                assertThat(send(client,"GET","/api/files/"+privateFile+"/content",null,ownerAccess).statusCode()).isEqualTo(200);
            }
            var second = Map.of("housing", Map.of("certificateFileIds",List.of(upload(client,ownerAccess,"PROPERTY_OWNERSHIP")),
                    "certificateNumber","虚构追加证号","propertyLocation","虚构二栋二单元101"), "requestId", UUID.randomUUID());
            var addition = send(client,"POST","/api/owner/housing-applications",second,ownerAccess);
            assertThat(addition.statusCode()).isEqualTo(201);
            assertThat(data(addition).path("identityApplicationId").isNull()).isTrue();
            assertThat(data(send(client,"GET","/api/owner-applications",null,ownerAccess)).path("total").asInt()).isOne();
            Map<String,Object> content=new LinkedHashMap<>();
            content.put("rentalMode","WHOLE");content.put("title","HTTP虚构验证房源");content.put("city","测试城");content.put("district","测试区");content.put("community","HTTP虚构小区");
            content.put("address","仅用于HTTP验收的虚构门牌"+owner);content.put("description","虚构房源，测试后删除");content.put("ownershipFileId",proof);content.put("photoFileIds",List.of(photo));
            content.put("units",List.of(Map.of("code","WHOLE","name","整套","area",60,"monthlyRentFen",300000)));
            var created=send(client,"POST","/api/owner/properties",content,ownerAccess);assertThat(created.statusCode()).isEqualTo(201);long id=data(created).path("id").asLong();
            var pending=send(client,"POST","/api/owner/properties/"+id+"/submit",Map.of("version",0),ownerAccess);assertThat(pending.statusCode()).isEqualTo(200);
            var approved=send(client,"POST","/api/admin/properties/"+id+"/review",Map.of("version",1,"approve",true,"reason","虚构产权和地址核对"),adminAccess);assertThat(approved.statusCode()).isEqualTo(200);
            var published=send(client,"PUT","/api/owner/properties/"+id+"/publication",Map.of("version",2,"published",true),ownerAccess);assertThat(published.statusCode()).isEqualTo(200);
            var publicResponse=send(client,"GET","/api/properties/"+id,null,null);assertThat(publicResponse.statusCode()).isEqualTo(200);
            assertThat(data(publicResponse).path("address").isNull()).isTrue();assertThat(data(publicResponse).path("ownershipFileId").isNull()).isTrue();
            long unitId = data(created).path("units").get(0).path("id").asLong();
            String endpoint = "/api/properties/" + id + "/units/" + unitId;
            var unitResponse = send(client, "GET", endpoint, null, null);
            assertThat(unitResponse.statusCode()).isEqualTo(200);
            var unit = data(unitResponse).path("unit");
            assertThat(unit.path("monthlyRentFen").asLong()).isEqualTo(300000);
            assertThat(unit.path("details").path("description").asText()).isEqualTo(content.get("description"));
            assertThat(unit.path("details").path("photoFileIds").get(0).asLong()).isEqualTo(photo);
            assertThat(data(unitResponse).path("otherRooms").isEmpty()).isTrue();
            assertThat(send(client, "GET", "/api/properties/" + id + "/units/" + (unitId + 1), null, null).statusCode()).isEqualTo(404);
            content.put("description","编辑后的虚构说明");
            var edited=send(client,"PUT","/api/owner/properties/"+id,Map.of("version",3,"content",content),ownerAccess);assertThat(edited.statusCode()).isEqualTo(200);
            assertThat(data(edited).path("status").asText()).isEqualTo("DRAFT");assertThat(data(edited).path("published").asBoolean()).isFalse();
            assertThat(send(client,"GET","/api/properties/"+id,null,null).statusCode()).isEqualTo(404);
            assertThat(send(client, "GET", endpoint, null, null).statusCode()).isEqualTo(404);
            assertThat(data(send(client,"GET","/api/owner/properties/"+id+"/revisions",null,ownerAccess)).path("total").asInt()).isEqualTo(2);
            assertThat(send(client,"PUT","/api/owner/properties/"+id,Map.of("version",3,"content",content),ownerAccess).statusCode()).isEqualTo(409);
            assertThat(send(client,"POST","/api/auth/logout",Map.of("refreshToken",ownerLogin.path("refreshToken").asText()),null).statusCode()).isEqualTo(200);
            assertThat(send(client,"GET","/api/me",null,ownerAccess).statusCode()).isEqualTo(401);
        }
    }

    /** 注册本测试的随机账号，密码仅在进程内构造，不打印凭证。 */
    private long register(HttpClient client) throws Exception {
        String name="live_oc_"+UUID.randomUUID().toString().replace("-","").substring(0,16);usernames.add(name);
        var response=send(client,"POST","/api/auth/register",Map.of("username",name,"password","FixtureRent123!"),null);
        assertThat(response.statusCode()).isEqualTo(201);return data(response).path("id").asLong();
    }

    /** 获取本测试账号的JSON双Token，不配置Cookie管理器。 */
    private JsonNode login(HttpClient client,int index) throws Exception {
        var response=send(client,"POST","/api/auth/login",Map.of("username",usernames.get(index),"password","FixtureRent123!"),null);
        assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().allValues("Set-Cookie")).isEmpty();return data(response);
    }

    /** 通过真实multipart请求上传虚构PNG，验证Servlet边界和文件元数据接口。 */
    private long upload(HttpClient client,String access,String purpose) throws Exception {
        String boundary="fixture-"+UUID.randomUUID();var output=new ByteArrayOutputStream();
        output.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\n"+purpose+"\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"fictional.png\"\r\nContent-Type: image/png\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        output.write(FileTestImages.image("png",4,4));output.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/files")).header("Authorization","Bearer "+access)
                .header("Content-Type","multipart/form-data; boundary="+boundary).POST(HttpRequest.BodyPublishers.ofByteArray(output.toByteArray())).build();
        var response=client.send(request,HttpResponse.BodyHandlers.ofString());assertThat(response.statusCode()).isEqualTo(201);return data(response).path("id").asLong();
    }

    /** 发送当前临时后端的HTTP请求，按需设置JSON及Access Token。 */
    private HttpResponse<String> send(HttpClient client,String method,String path,Object body,String access) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));if(access!=null)request.header("Authorization","Bearer "+access);
        if(body!=null)request.header("Content-Type","application/json");
        request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return client.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }

    /** 提取统一响应的业务数据，仅对JSON接口调用。 */
    private JsonNode data(HttpResponse<String> response){return json.readTree(response.body()).path("data");}

    /** 只清理随机Redis命名空间；随机数据库与临时上传目录由测试上下文关闭时清理。 */
    @AfterEach
    void cleanup() {
        try(var keys=redis.scan(ScanOptions.scanOptions().match(NAMESPACE+":*").count(100).build())){while(keys.hasNext())redis.delete(keys.next());}
    }

    /** 为临时HTTP后端提供独立的MySQL库。 */
    @TestConfiguration static class Config {
        /** 创建测试专用随机库并按正式DDL初始化。 */
        @Bean(destroyMethod="close") WalletTestDatabase database() throws Exception {
            return new WalletTestDatabase("enjoy_rent_schema.sql");
        }
        /** 只向测试后端注入本次独立数据源。 */
        @Bean(destroyMethod="") DataSource dataSource(WalletTestDatabase database) { return database.source(); }
    }
}
