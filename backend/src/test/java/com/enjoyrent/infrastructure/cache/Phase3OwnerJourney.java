package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.catalog.dto.CatalogContracts.RentalMode;
import com.enjoyrent.catalog.dto.CatalogContracts.UnitInput;
import com.enjoyrent.catalog.dto.CatalogContracts.Write;
import com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.Node;
import com.enjoyrent.owner.dto.OwnerContracts.HousingMaterials;
import com.enjoyrent.owner.dto.OwnerContracts.Submit;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Creates the approved dwelling and unit used by the remaining cross-module HTTP journey. */
final class Phase3OwnerJourney {
    record Listing(long ownerId, String ownerToken, long application, long housing,
                   long property, long unit, long propertyVersion, String adminToken) {}

    static Listing publish(Node a, Node b, JdbcTemplate db) throws Exception {
        var ownerLogin = credentials("journey_owner_");
        var adminLogin = credentials("journey_admin_");
        long ownerId = a.data(a.send("/api/auth/register","POST",ownerLogin,null),201).path("id").asLong();
        long adminId = b.data(b.send("/api/auth/register","POST",adminLogin,null),201).path("id").asLong();
        db.update("INSERT INTO user_role(user_id,role) VALUES(?,'ADMIN')",adminId);
        String applicant = login(a,ownerLogin), admin = login(b,adminLogin);
        String address = "隔离联调花园一栋一单元301室";
        long front = file(db,ownerId,"OWNER_IDENTITY",false);
        long back = file(db,ownerId,"OWNER_IDENTITY",false);
        long deed = file(db,ownerId,"PROPERTY_OWNERSHIP",false);
        long photo = file(db,ownerId,"PUBLIC_IMAGE",true);
        var form = new Submit("联调虚构申请人",List.of(front,back),
                new HousingMaterials(List.of(deed),"联调虚构产权证号",address),UUID.randomUUID());
        var submitted = a.data(a.send("/api/owner-applications","POST",form,applicant),201);
        long identity = submitted.path("id").asLong();
        var first = submitted.path("firstHousing");
        long housing = first.path("id").asLong();
        assertThat(submitted.path("status").asText()).isEqualTo("PENDING");
        assertThat(first.path("status").asText()).isEqualTo("PENDING");
        assertThat(first.path("identityApplicationId").asLong()).isEqualTo(identity);
        assertThat(first.path("applicantUserId").asLong()).isEqualTo(ownerId);
        var retried = b.data(b.send("/api/owner-applications","POST",form,applicant),201);
        assertThat(retried.path("id").asLong()).isEqualTo(identity);
        assertThat(retried.path("firstHousing").path("id").asLong()).isEqualTo(housing);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM owner_application WHERE applicant_user_id=?",Long.class,ownerId)).isOne();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM owner_housing_application WHERE applicant_user_id=?",Long.class,ownerId)).isOne();

        var identityDecision = Map.of("approve",true,"reason","已核对虚构身份材料",
                "identityNumber",String.format(Locale.ROOT,"000000%012d",ownerId));
        var reviewed = b.data(b.send("/api/admin/owner-applications/"+identity+"/review","POST",identityDecision,admin),200);
        assertThat(reviewed.path("status").asText()).isEqualTo("APPROVED");
        assertThat(reviewed.path("firstHousing").path("status").asText()).isEqualTo("PENDING");
        assertThat(ownerRoles(db,ownerId)).isZero();
        assertThat(a.send("/api/owner/housing-applications","GET",null,applicant).statusCode()).isEqualTo(403);
        var dwelling = a.data(a.send("/api/admin/housing-applications/"+housing+"/review","POST",
                Map.of("approve",true,"reason","已核对权利人、证号和坐落"),admin),200);
        assertThat(dwelling.path("status").asText()).isEqualTo("APPROVED");
        assertThat(ownerRoles(db,ownerId)).isOne();
        String owner = login(a,ownerLogin);

        var content = new Write(RentalMode.WHOLE,"联调花园整套住房","杭州市","西湖区","联调花园",address,
                "跨模块验收使用的虚构房源",deed,List.of(photo),List.of(new UnitInput("WHOLE","整套住房",
                new BigDecimal("60.00"),280000L)),"浙江省");
        var draft = a.data(a.send("/api/owner/properties","POST",content,owner),201);
        long property = draft.path("id").asLong(), unit = draft.path("units").get(0).path("id").asLong();
        assertThat(draft.path("housingApplicationId").asLong()).isEqualTo(housing);
        assertThat(db.queryForObject("SELECT rental_property_id FROM owner_housing_application WHERE id=?",Long.class,housing)).isEqualTo(property);
        String detail = "/api/properties/"+property;
        for (Node node : List.of(a,b)) assertThat(node.send(detail,"GET",null,null).statusCode()).isEqualTo(404);
        var pending = a.data(a.send("/api/owner/properties/"+property+"/submit","POST",Map.of("version",draft.path("version").asLong()),owner),200);
        var approved = b.data(b.send("/api/admin/properties/"+property+"/review","POST",
                Map.of("version",pending.path("version").asLong(),"approve",true,"reason","房源发布审核通过"),admin),200);
        var published = a.data(a.send("/api/owner/properties/"+property+"/publication","PUT",
                Map.of("version",approved.path("version").asLong(),"published",true),owner),200);
        long version = published.path("version").asLong();
        for (Node node : List.of(a,b)) {
            var visible = node.data(node.send(detail,"GET",null,null),200);
            assertThat(visible.path("id").asLong()).isEqualTo(property);
            assertThat(visible.path("version").asLong()).isEqualTo(version);
            assertThat(visible.path("units").get(0).path("id").asLong()).isEqualTo(unit);
            assertThat(visible.path("address").isNull()).isTrue();
            assertThat(visible.path("ownershipFileId").isNull()).isTrue();
            assertThat(visible.path("housingApplicationId").isNull()).isTrue();
        }
        System.out.printf("JOURNEY_OWNER application=%d housing=%d owner=%d property=%d unit=%d version=%d roles=0,1 draft=404,404 published=200,200%n",
                identity,housing,ownerId,property,unit,version);
        return new Listing(ownerId,owner,identity,housing,property,unit,version,admin);
    }

    private static Map<String,String> credentials(String prefix) {
        return Map.of("username",prefix+UUID.randomUUID().toString().substring(0,8),"password","FixtureRent123!");
    }
    private static String login(Node node,Map<String,String> credentials) throws Exception {
        return node.data(node.send("/api/auth/login","POST",credentials,null),200).path("accessToken").asText();
    }
    private static long ownerRoles(JdbcTemplate db,long ownerId) {
        return db.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role='OWNER'",Long.class,ownerId);
    }
    private static long file(JdbcTemplate db,long owner,String purpose,boolean visible) {
        String key = "journey/"+UUID.randomUUID();
        db.update("""
                INSERT INTO file_object(uploader_user_id,storage_key,original_filename,media_type,size_bytes,sha256,visibility,purpose,status)
                VALUES(?,?,'fixture.png','image/png',10,SHA2(?,256),?,?,'READY')
                """,owner,key,key,visible?"PUBLIC":"PRIVATE",purpose);
        return db.queryForObject("SELECT id FROM file_object WHERE storage_key=?",Long.class,key);
    }
}
