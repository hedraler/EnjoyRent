package com.enjoyrent.promotion.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

class CreatorEnrollmentLiveIT extends CreatorHttpTestSupport {
    private static final String MINE="/api/me/creator-enrollment";
    private static final String QUEUE="/api/admin/creator-applications";
    Map<String,Object> draft(){
        return new HashMap<>(Map.of("displayName","真实接口测试署名","agreeRules",true,"sampleType","DRAFT",
                "draftTitle","","draftBody","第一次看房时，我会记录卧室窗户的朝向。","requestId",UUID.randomUUID()));
    }
    int roleCount(Account user,String role){
        return db.queryForObject("SELECT COUNT(*) FROM user_role WHERE user_id=? AND role=?",Integer.class,user.id(),role);
    }

    @Test void reviewSeparatesApplicationFromRoleAndSnapshotsOnlyEligiblePosts() throws Exception {
        var applicant=account("OWNER");
        var admin=account("ADMIN");
        var other=account(null);
        body(send("GET",MINE,null,null),401);
        body(send("GET",QUEUE,null,applicant),403);
        assertThat(body(send("GET",MINE,null,applicant),200).isNull()).isTrue();
        var valid=draft();
        for(var bad:List.of(Map.<String,Object>of("displayName"," "),Map.<String,Object>of("draftBody"," \t　\n"),
                Map.<String,Object>of("agreeRules",false))) {
            var request=new HashMap<>(valid); request.putAll(bad);
            body(send("POST",MINE,request,applicant),400);
        }
        long own=post(applicant,"窗边书桌的观察"), hidden=post(applicant,"已隐藏的观察"), foreign=post(other,"另一人的笔记");
        body(send("POST","/api/posts/"+hidden+"/hide",Map.of("version",0,"reason","本人隐藏"),applicant),200);
        long promotion=promotionFixture(applicant,other);
        var candidates=body(send("GET",MINE+"/posts?page=1&size=10",null,applicant),200);
        assertThat(candidates.path("total").asLong()).isOne();
        assertThat(candidates.path("items").get(0).path("id").asLong()).isEqualTo(own);
        assertThat(body(send("GET",MINE+"/posts?q=nonmatching",null,applicant),200).path("total").asLong()).isZero();
        for(long id:List.of(hidden,foreign,promotion)) {
            var request=draft();request.put("sampleType","POST");request.put("postId",id);
            assertThat(send("POST",MINE,request,applicant).statusCode()).isBetween(400,499);
        }
        var first=body(send("POST",MINE,valid,applicant),200);
        assertThat(first.path("status").asText()).isEqualTo("PENDING");
        assertThat(first.path("sampleTitle").asText()).isEmpty();
        long id=first.path("id").asLong();
        assertThat(body(send("POST",MINE,valid,applicant),200).path("id").asLong()).isEqualTo(id);
        assertThat(roleCount(applicant,"CREATOR")).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM community_post WHERE author_user_id=?",Integer.class,applicant.id())).isEqualTo(3);
        body(send("GET","/api/creator/overview",null,applicant),403);
        body(send("POST",QUEUE+"/"+id+"/review",Map.of("approve",true),other),403);
        body(send("POST",QUEUE+"/"+id+"/review",Map.of("approve",false,"reason","  "),admin),400);
        body(send("POST",QUEUE+"/"+id+"/review",Map.of("approve",false,"reason","请补充具体观察"),admin),200);
        assertThat(body(send("GET",MINE,null,applicant),200).path("reviewReason").asText()).isEqualTo("请补充具体观察");
        assertThat(roleCount(applicant,"CREATOR")).isZero();
        var retry=draft();retry.put("sampleType","POST");retry.put("postId",own);retry.put("draftBody","保留手写稿仅用于本人回填");
        JsonNode updated=body(send("POST",MINE,retry,applicant),200);
        long next=updated.path("id").asLong();
        assertThat(next).isNotEqualTo(id);
        body(send("POST","/api/posts/"+own+"/hide",Map.of("version",0,"reason","投稿后本人隐藏"),applicant),200);
        var reviewer=body(send("GET",QUEUE+"/"+next,null,admin),200);
        assertThat(reviewer.path("sampleTitle").asText()).isEqualTo("窗边书桌的观察");
        assertThat(reviewer.toString()).doesNotContain("保留手写稿仅用于本人回填");
        assertThat(body(send("GET",MINE,null,applicant),200).path("draftBody").asText()).isEqualTo(retry.get("draftBody"));
        assertThat(body(send("POST",QUEUE+"/"+next+"/review",Map.of("approve",true),admin),200).path("status").asText()).isEqualTo("APPROVED");
        var roles=body(send("GET","/api/me",null,applicant),200).path("roles").toString();
        assertThat(roles).contains("TENANT","OWNER","CREATOR");
        assertThat(roleCount(applicant,"CREATOR")).isOne();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM cooperation WHERE creator_user_id=? AND status='ACTIVE'",Integer.class,applicant.id())).isZero();
        System.out.println("CREATOR_ENROLLMENT_HTTP_ROLE_AND_POST_VALIDATION=passed");
    }

    // Historical promotion posts can belong to an account without a current creator role.
    private long promotionFixture(Account author, Account owner){
        db.update("INSERT INTO verified_owner(id,identity_hash,legal_name) VALUES(901,REPEAT('1',64),'测试产权人')");
        db.update("INSERT INTO rental_property(id,owner_user_id,verified_owner_id,rental_mode,address_key) VALUES(901,?,901,'WHOLE',REPEAT('a',64))",owner.id());
        db.update("INSERT INTO rental_unit(id,property_id,unit_code) VALUES(901,901,'WHOLE')");
        db.update("""
                INSERT INTO cooperation(id,unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,rules_version,expires_at,request_id)
                VALUES(901,901,?,?,1000,0,'v1',UTC_TIMESTAMP()+INTERVAL 7 DAY,UUID())
                """,owner.id(),author.id());
        db.update("INSERT INTO community_post(author_user_id,title,body,photo_ids_json,cooperation_id) VALUES(?,'历史推广帖','用于权限验证',JSON_ARRAY(),901)",author.id());
        return db.queryForObject("SELECT id FROM community_post WHERE cooperation_id=901",Long.class);
    }

    @Test @EnabledIfSystemProperty(named="creator.browser",matches="true")
    void browserUsesLiveApplicationAndReviewEndpoints() throws Exception {
        var applicant = account(null);
        var reviewer = account("ADMIN");
        runBrowser("creator-enrollment-live.mjs", Map.of("CREATOR_IT_USER", applicant.name(),
                "CREATOR_IT_PASS", applicant.password(), "CREATOR_IT_ADMIN", reviewer.name(),
                "CREATOR_IT_ADMIN_PASS", reviewer.password()));
    }
}
