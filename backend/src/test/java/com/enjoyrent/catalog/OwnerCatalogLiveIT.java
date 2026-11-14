package com.enjoyrent.catalog;

import com.enjoyrent.infrastructure.file.FileTestImages;
import com.enjoyrent.infrastructure.file.storage.FileStorage;
import org.junit.jupiter.api.Test;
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

/** 房东与房源的真实HTTP端到端验收，验证真实上传、审核授予角色、上架及修改下架。会启动随机本机端口的临时后端，仅在用户明确批准后显式运行；仅创建并清理自己的随机测试数据。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class OwnerCatalogLiveIT {
    private static final String NAMESPACE="enjoy-rent:catalog-live:"+UUID.randomUUID();
    @Value("${local.server.port}") int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired FileStorage storage;
    private final List<Long> userIds=new ArrayList<>();
    private final List<String> usernames=new ArrayList<>();

    /** 使用本地数据库变量及独立Redis命名空间和虚构身份摘要密钥，不输出连接凭据。 */
    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        Path env=Files.exists(Path.of(".env"))?Path.of(".env"):Path.of("../.env");
        if(Files.exists(env))for(String line:Files.readAllLines(env)){
            String text=line.trim();int split=text.indexOf('=');if(split<1||text.startsWith("#"))continue;
            String name=text.substring(0,split).trim();if(!Set.of("MYSQL_DATABASE","MYSQL_USER","MYSQL_PASSWORD").contains(name))continue;
            String value=text.substring(split+1).trim();if(value.length()>=2&&((value.startsWith("\"")&&value.endsWith("\""))||(value.startsWith("'")&&value.endsWith("'"))))value=value.substring(1,value.length()-1);
            String actual=System.getenv(name)==null?value:System.getenv(name);registry.add(name,()->actual);
        }
        Path key=Files.createTempFile("owner-live-key-",".bin");Files.write(key,new byte[32]);key.toFile().deleteOnExit();
        registry.add("app.owner.identity-key-file",key::toString);
        registry.add("app.auth.redis-namespace",()->NAMESPACE);
        registry.add("server.address",()->"127.0.0.1");
    }

    /** 通过真实HTTP完成最小业务链，并在结束时清理账号、身份、文件、房源及认证状态。 */
    @Test
    void realUploadOwnerReviewPropertyPublicationAndRevision() throws Exception {
        try(HttpClient client=HttpClient.newHttpClient()){
            long owner=register(client),admin=register(client);
            jdbc.update("INSERT INTO user_role(user_id,role) VALUES(?,'ADMIN')",admin);
            JsonNode ownerLogin=login(client,0),adminLogin=login(client,1);
            String ownerAccess=ownerLogin.path("accessToken").asText(),adminAccess=adminLogin.path("accessToken").asText();
            long identity=upload(client,ownerAccess,"OWNER_IDENTITY"),proof=upload(client,ownerAccess,"PROPERTY_OWNERSHIP"),photo=upload(client,ownerAccess,"PUBLIC_IMAGE");
            assertThat(send(client,"GET","/api/files/"+identity+"/content",null,null).statusCode()).isEqualTo(404);
            assertThat(send(client,"GET","/api/files/"+photo+"/content",null,null).statusCode()).isEqualTo(200);
            var privateContent=send(client,"GET","/api/files/"+identity+"/content",null,adminAccess);
            assertThat(privateContent.statusCode()).isEqualTo(200);
            assertThat(privateContent.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
            var application=send(client,"POST","/api/owner-applications",Map.of("legalName","HTTP虚构测试人","identityFileIds",List.of(identity)),ownerAccess);
            assertThat(application.statusCode()).isEqualTo(201);long applicationId=data(application).path("id").asLong();
            var review=send(client,"POST","/api/admin/owner-applications/"+applicationId+"/review",Map.of("approve",true,"reason","真实HTTP虚构材料核验","identityNumber",String.format(Locale.ROOT,"000000%012d",owner)),adminAccess);
            assertThat(review.statusCode()).isEqualTo(200);
            assertThat(data(send(client,"GET","/api/me",null,ownerAccess)).path("roles").toString()).contains("OWNER");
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
            content.put("description","编辑后的虚构说明");
            var edited=send(client,"PUT","/api/owner/properties/"+id,Map.of("version",3,"content",content),ownerAccess);assertThat(edited.statusCode()).isEqualTo(200);
            assertThat(data(edited).path("status").asText()).isEqualTo("DRAFT");assertThat(data(edited).path("published").asBoolean()).isFalse();
            assertThat(send(client,"GET","/api/properties/"+id,null,null).statusCode()).isEqualTo(404);
            assertThat(data(send(client,"GET","/api/owner/properties/"+id+"/revisions",null,ownerAccess)).path("total").asInt()).isEqualTo(2);
            assertThat(send(client,"PUT","/api/owner/properties/"+id,Map.of("version",3,"content",content),ownerAccess).statusCode()).isEqualTo(409);
            assertThat(send(client,"POST","/api/auth/logout",Map.of("refreshToken",ownerLogin.path("refreshToken").asText()),null).statusCode()).isEqualTo(200);
            assertThat(send(client,"GET","/api/me",null,ownerAccess).statusCode()).isEqualTo(401);
        }finally{cleanup();}
    }

    /** 注册本测试的随机账号，密码仅在进程内构造，不打印凭证。 */
    private long register(HttpClient client) throws Exception {
        String name="live_oc_"+UUID.randomUUID().toString().replace("-","").substring(0,16);usernames.add(name);
        var response=send(client,"POST","/api/auth/register",Map.of("username",name,"password","FixtureRent123!"),null);
        assertThat(response.statusCode()).isEqualTo(201);long id=data(response).path("id").asLong();userIds.add(id);return id;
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

    /** 清理本测试账号的所有关联数据和存储对象，保留既有业务数据。 */
    private void cleanup() throws Exception {
        // 注册请求成功但响应解析失败时，仍以已生成的随机用户名找回测试账号。
        for(String name:usernames)for(long id:jdbc.queryForList("SELECT id FROM app_user WHERE username=?",Long.class,name))if(!userIds.contains(id))userIds.add(id);
        Set<Long> identities=new HashSet<>();
        for(long user:userIds){
            identities.addAll(jdbc.queryForList("SELECT verified_owner_id FROM owner_profile WHERE user_id=?",Long.class,user));
            for(long id:jdbc.queryForList("SELECT id FROM rental_property WHERE owner_user_id=?",Long.class,user)){
                jdbc.update("DELETE FROM review_event WHERE subject_type='PROPERTY' AND subject_id=?",id);jdbc.update("DELETE FROM property_revision WHERE property_id=?",id);jdbc.update("DELETE FROM rental_unit WHERE property_id=?",id);jdbc.update("DELETE FROM rental_property WHERE id=?",id);
            }
            for(long id:jdbc.queryForList("SELECT id FROM owner_application WHERE applicant_user_id=?",Long.class,user))jdbc.update("DELETE FROM review_event WHERE subject_type='OWNER' AND subject_id=?",id);
            jdbc.update("DELETE FROM owner_application WHERE applicant_user_id=?",user);jdbc.update("DELETE FROM owner_profile WHERE user_id=?",user);
            for(String key:jdbc.queryForList("SELECT storage_key FROM file_object WHERE uploader_user_id=?",String.class,user))storage.delete(key);
            jdbc.update("DELETE FROM file_object WHERE uploader_user_id=?",user);
        }
        for(long identity:identities)jdbc.update("DELETE FROM verified_owner WHERE id=?",identity);
        for(long user:userIds){jdbc.update("DELETE FROM user_role WHERE user_id=?",user);jdbc.update("DELETE FROM app_user WHERE id=?",user);}
        try(var keys=redis.scan(ScanOptions.scanOptions().match(NAMESPACE+":*").count(100).build())){while(keys.hasNext())redis.delete(keys.next());}
    }
}
