package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.wallet.WalletTestDatabase;
import java.io.ByteArrayOutputStream;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.*;
import tools.jackson.databind.JsonNode;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP, owner-scoped upload and two distinct accounts in an isolated database. */
class PersonalProfileHttpIT {
    @TempDir Path directory;
    private static int browserPort;
    static final Path repo=(Files.isDirectory(Path.of("frontend-user"))?Path.of(""):Path.of("..")).toAbsolutePath().normalize();
    static final String password="FixtureProfile123!";

    @ActiveProfiles("demo")
    @TestPropertySource(properties={"phase1.group=personal-profile","app.business-cache.mode=DIRECT"})
    static class ProfileNode extends NodeConfig {
        @DynamicPropertySource static void origin(DynamicPropertyRegistry r) {
            r.add("app.conversations.allowed-origins",()->"http://127.0.0.1:"+browserPort);
        }
    }

    @Test void oldProfileMigrationRetainsAccountAndContactDefaults() throws Exception {
        try(var db=new WalletTestDatabase("create_file_object_table.sql")) {
            var sql=new JdbcTemplate(db.source());
            sql.execute("""
                    CREATE TABLE user_profile(user_id BIGINT PRIMARY KEY,display_name VARCHAR(40) NOT NULL,
                     bio VARCHAR(500) NOT NULL,updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                     ON UPDATE CURRENT_TIMESTAMP(3),FOREIGN KEY(user_id) REFERENCES app_user(id)) ENGINE=InnoDB
                    """);
            sql.update("INSERT INTO app_user(username,password_hash) VALUES('profile_old','fixture')");
            sql.update("INSERT INTO user_profile(user_id,display_name,bio) SELECT id,'旧昵称','旧简介' FROM app_user");
            var before=sql.queryForMap("SELECT u.id,u.created_at,p.display_name,p.bio,p.updated_at FROM app_user u JOIN user_profile p ON p.user_id=u.id");
            new ResourceDatabasePopulator(new FileSystemResource(repo.resolve("infra/sql/migrate_personal_profile.sql"))).execute(db.source());
            assertThat(sql.queryForMap("SELECT u.id,u.created_at,p.display_name,p.bio,p.updated_at FROM app_user u JOIN user_profile p ON p.user_id=u.id")).isEqualTo(before);
            assertThat(sql.queryForObject("SELECT COUNT(*) FROM user_profile WHERE avatar_file_id IS NULL AND email IS NULL AND contact IS NULL",Integer.class)).isOne();
        }
    }

    @Test void saveReloadPublicPrivacyAndAnniversary() throws Exception {
        files=directory;
        var pair=KeyPairGenerator.getInstance("RSA").generateKeyPair();
        pem("private",pair.getPrivate().getEncoded()); pem("public",pair.getPublic().getEncoded());
        Files.write(directory.resolve("owner.key"),new byte[32]);
        try(var port=new java.net.ServerSocket(0,1,InetAddress.getLoopbackAddress())) {browserPort=port.getLocalPort();}
        try(var db=new WalletTestDatabase("enjoy_rent_schema.sql")) {
            database=db;
            try(var n=new Node(ProfileNode.class)) {
                try {
                    var sql=new JdbcTemplate(db.source());
                    var mine=Map.of("username","profile_window","password",password);
                    var other=Map.of("username","profile_guest","password",password);
                    long id=n.data(n.send("/api/auth/register","POST",mine,null),201).path("id").asLong();
                    long peer=n.data(n.send("/api/auth/register","POST",other,null),201).path("id").asLong();
                    String token=login(n,mine), guest=login(n,other);
                    n.data(n.send("/api/profile","GET",null,null),401);
                    String home="/api/users/"+id+"/home", author="/api/users/"+id+"/profile";
                    var initial=n.data(n.send("/api/profile","GET",null,token),200);
                    assertThat(initial.path("avatarFileId").isNull()).isTrue();
                    assertThat(initial.path("membershipYears").asInt()).isZero();
                    ZoneId zone=ZoneId.of("Asia/Shanghai");
                    LocalDate anniversary=LocalDate.now(zone).minusYears(2);
                    for(int days:new int[]{1,0}) {
                        LocalDate registration=anniversary.plusDays(days);
                        sql.update("UPDATE app_user SET created_at=? WHERE id=?",java.sql.Timestamp.from(registration.atStartOfDay(zone).toInstant()),id);
                        JsonNode self=n.data(n.send("/api/profile","GET",null,token),200);
                        assertThat(self.path("joinedOn").asText()).isEqualTo(registration.toString());
                        assertThat(self.path("membershipYears").asInt()).isEqualTo(2-days);
                        assertThat(n.data(n.send(home,"GET",null,null),200).path("membershipYears").asInt()).isEqualTo(2-days);
                    }
                    var before=sql.queryForMap("SELECT id,username,created_at FROM app_user WHERE id=?",id);
                    long avatar=upload(n,token,"PUBLIC_IMAGE"), otherImage=upload(n,guest,"PUBLIC_IMAGE"), evidence=upload(n,token,"OWNER_IDENTITY");
                    var input=new HashMap<String,Object>(Map.of("displayName"," 窗前的小满 ","bio","周末去找有阳台的小屋。","avatarFileId",avatar,
                            "email","room@example.test","contact","13800000000","username","changed","userId",peer,"joinedOn","2000-01-01","membershipYears",99));
                    var saved=n.data(n.send("/api/profile","PUT",input,token),200);
                    assertThat(saved.path("displayName").asText()).isEqualTo("窗前的小满");
                    assertThat(saved.path("avatarFileId").asLong()).isEqualTo(avatar);
                    assertThat(saved.path("membershipYears").asInt()).isEqualTo(2);
                    assertThat(sql.queryForMap("SELECT id,username,created_at FROM app_user WHERE id=?",id)).isEqualTo(before);
                    assertThat(n.data(n.send("/api/profile","GET",null,login(n,mine)),200)).isEqualTo(saved);
                    var peerProfile=n.data(n.send("/api/profile?userId="+id,"GET",null,guest),200);
                    assertThat(peerProfile.path("userId").asLong()).isEqualTo(peer);
                    assertThat(peerProfile.path("displayName").asText()).isEqualTo("profile_guest");
                    assertThat(peerProfile.path("contact").isNull() && peerProfile.path("email").isNull()).isTrue();
                    for(String endpoint:List.of(home,author)) for(String viewer:new String[]{null,guest}) {
                        var pub=n.data(n.send(endpoint,"GET",null,viewer),200);
                        assertThat(pub.path("avatarFileId").asLong()).as("avatar in %s, signed in: %s",endpoint,viewer!=null).isEqualTo(avatar);
                        for(String field:List.of("email","contact","joinedOn","createdAt")) assertThat(pub.has(field)).isFalse();
                        assertThat(pub.toString()).doesNotContain("room@example.test","13800000000");
                    }
                    var post=n.data(n.send("/api/posts","POST",Map.of("title","周末的小屋整理笔记",
                            "body","把书桌挪到窗前，早上打开窗就能听见鸟鸣。","photoFileIds",List.of(avatar),
                            "province","浙江省","city","杭州市","district","西湖区"),token),200);
                    String comments="/api/posts/"+post.path("id").asLong()+"/comments";
                    n.data(n.send(comments,"POST",Map.of("body","也喜欢这里的自然光。","requestId",UUID.randomUUID()),token),200);
                    for(String list:List.of(comments,home+"/posts")) {
                        var embedded=n.data(n.send(list,"GET",null,null),200).path("items").get(0).path("author");
                        assertThat(embedded.path("avatarFileId").asLong()).as("public author in %s",list).isEqualTo(avatar);
                        assertThat(embedded.path("displayName").asText()).isEqualTo("窗前的小满");
                        assertThat(embedded.has("email") || embedded.has("contact")).isFalse();
                    }
                    var photo=n.http.send(HttpRequest.newBuilder(URI.create(n.base+"/api/files/"+avatar+"/content")).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
                    assertThat(photo.statusCode()).isEqualTo(200);
                    assertThat(photo.headers().firstValue("Content-Type")).hasValue("image/jpeg");
                    assertThat(photo.body().length).isPositive();
                    for(long invalid:new long[]{otherImage,evidence,Long.MAX_VALUE}) {
                        var bad=new HashMap<>(input); bad.put("avatarFileId",invalid); bad.put("displayName","不应写入");
                        n.data(n.send("/api/profile","PUT",bad,token),400);
                    }
                    for(var invalid:List.of(Map.of("displayName","  "),Map.of("displayName","木".repeat(41)),
                            Map.of("displayName","名字","bio","好".repeat(501)),Map.of("displayName","名字","email","invalid@"),
                            Map.of("displayName","名字","contact","x".repeat(101)))) n.data(n.send("/api/profile","PUT",invalid,token),400);
                    assertThat(n.data(n.send("/api/profile","GET",null,token),200)).isEqualTo(saved);
                    var compatible=n.data(n.send("/api/profile","PUT",Map.of("displayName","🌿".repeat(40),"bio","好".repeat(500)),token),200);
                    assertThat(compatible.path("email").asText()).isEqualTo("room@example.test");
                    assertThat(compatible.path("contact").asText()).isEqualTo("13800000000");
                    assertThat(compatible.path("avatarFileId").asLong()).isEqualTo(avatar);
                    var cleared=n.data(n.send("/api/profile","PUT",Map.of("displayName","窗前的小满","bio","","email","","contact",""),token),200);
                    assertThat(cleared.path("email").isNull() && cleared.path("contact").isNull()).isTrue();
                    if(Boolean.getBoolean("test.profile.browser")) browser(n,id);
                    System.out.println("PROFILE_HTTP_OK owner-readback anonymous-and-peer-privacy post-and-comment-authors years=1,2 file-ownership immutable-account");
                } finally {
                    try(var keys=n.redis.scan(ScanOptions.scanOptions().match(ROOT+"*").count(128).build())) {while(keys.hasNext()) n.redis.delete(keys.next());}
                }
            }
        } finally {database=null;}
    }

    private String login(Node n,Map<String,String> credentials) throws Exception {
        return n.data(n.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
    }
    private long upload(Node n,String token,String purpose) throws Exception {
        String boundary="profile"+UUID.randomUUID();
        var body=new ByteArrayOutputStream();
        body.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\n"+purpose+"\r\n--"+boundary
                +"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"avatar.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(Files.readAllBytes(repo.resolve("docs/designs/creator-workspace-assets/interior.jpg")));
        body.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        var req=HttpRequest.newBuilder(URI.create(n.base+"/api/files")).header("Authorization","Bearer "+token)
                .header("Content-Type","multipart/form-data; boundary="+boundary).POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        return n.data(n.http.send(req,HttpResponse.BodyHandlers.ofString()),201).path("id").asLong();
    }
    private void browser(Node n,long id) throws Exception {
        var log=repo.resolve(".local/personal-profile-browser.log");
        Files.createDirectories(log.getParent());
        var builder=new ProcessBuilder("node","frontend-user/e2e/personal-profile-live.mjs",n.base,String.valueOf(browserPort),String.valueOf(id))
                .directory(repo.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().put("PROFILE_TEST_PASSWORD",password);
        var child=builder.start();
        try {
            assertThat(child.waitFor(140,TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).as(Files.readString(log)).isZero();
        } finally { if(child.isAlive()) child.destroyForcibly(); }
    }
}
