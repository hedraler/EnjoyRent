package com.enjoyrent.promotion.controller;

import com.enjoyrent.infrastructure.file.model.FileActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 通过真实 HTTP 等待外层只读事务完成，捕获曾经只在提交时出现的回滚异常。 */
class CreatorContentAvailabilityLiveIT extends CreatorHttpTestSupport {
    @Autowired FileService filesService;

    @Test void mixedContentCommitsAndOffersStillRequireAnAvailableUnit() throws Exception {
        var creator = account("CREATOR");
        var owner = account("OWNER");
        var tenant = account(null);
        body(send("PUT", "/api/profile", Map.of("displayName", "林予安", "bio", ""), creator), 200);
        seedRooms(owner);

        long ordinary = post(creator, "周末步行，记下小区附近的三家菜店");
        long removed = promote(creator, owner, 73, "傍晚看房记：沿河一侧的采光", "interior.jpg");
        long rented = promote(creator, owner, 72, "文溪里看房手记：朝南主卧的午后", "bedroom.jpg");
        long available = promote(creator, owner, 71, "沿着地铁去看房：文溪里的东向次卧", "living-room.jpg");
        body(send("POST", "/api/posts/" + removed + "/hide", Map.of("version", 0, "reason", "作者收起此帖"), creator), 200);
        db.update("UPDATE property_revision SET snapshot_json=JSON_REMOVE(snapshot_json,'$.units[2]') WHERE property_id=7");
        db.update("""
                INSERT INTO booking(id,unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,
                    request_id,starts_at,property_snapshot_json) VALUES(1,72,7,?,?,1,UUID(),UTC_TIMESTAMP(),JSON_OBJECT())
                """, tenant.id(), owner.id());
        db.update("""
                INSERT INTO lease_intent(booking_id,unit_id,tenant_user_id,owner_user_id,status,deadline,
                    owner_evidence_json,tenant_evidence_json) VALUES(1,72,?,?,'ACTIVE',UTC_TIMESTAMP(),JSON_ARRAY(),JSON_ARRAY())
                """, tenant.id(), owner.id());

        var promotions = page(creator, "promotion", 1, 8);
        assertThat(promotions.path("counts").path("all").asInt()).isEqualTo(3);
        assertThat(promotions.path("posts").path("total").asInt()).isEqualTo(3);
        var items = promotions.path("posts").path("items");
        assertThat(items.size()).isEqualTo(3);
        checkProperty(items.get(0), available, null);
        checkProperty(items.get(1), rented, "RENTED");
        checkProperty(items.get(2), removed, "UNIT_MISSING");
        assertThat(items.get(1).path("authorizationStatus").asText()).isEqualTo("ACTIVE");
        assertThat(items.get(1).path("post").path("cardActive").asBoolean()).isFalse();
        assertThat(items.get(2).path("post").path("status").asText()).isEqualTo("HIDDEN");
        assertThat(items.get(2).path("property").path("propertyId").isNull()).isTrue();
        assertThat(items.toString()).doesNotContain("仅供预约的门牌");

        var all = page(creator, "all", 1, 8).path("posts");
        assertThat(all.path("total").asInt()).isEqualTo(4);
        assertThat(all.path("items").size()).isEqualTo(4);
        var normal = all.path("items").get(3);
        assertThat(normal.path("post").path("id").asLong()).isEqualTo(ordinary);
        assertThat(normal.path("property").isNull()).isTrue();
        var secondPage = page(creator, "promotion", 2, 2).path("posts");
        assertThat(secondPage.path("total").asInt()).isEqualTo(3);
        assertThat(secondPage.path("items").size()).isOne();
        checkProperty(secondPage.path("items").get(0), removed, "UNIT_MISSING");
        assertOfferConflict(creator, 72, "该出租对象已经出租");
        assertOfferConflict(creator, 73, "房源未上架、正在复核或出租对象已移除");
        if (Boolean.getBoolean("creator.content.browser")) {
            runBrowser("creator-content-availability-live.mjs",
                    Map.of("CREATOR_IT_USER", creator.name(), "CREATOR_IT_PASS", creator.password()));
        }

        // 只在本测试的随机库中令真实租赁查询失败，并验证恢复后的下一次请求。
        db.execute("RENAME TABLE lease_intent TO unavailable_it_lease_intent");
        try {
            var response = send("GET", contentPath("promotion", 1, 8), null, creator);
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(json.readTree(response.body()).path("code").asInt()).isEqualTo(50301);
        } finally {
            db.execute("RENAME TABLE unavailable_it_lease_intent TO lease_intent");
        }
        checkProperty(page(creator, "promotion", 1, 8).path("posts").path("items").get(1), rented, "RENTED");
        db.update("UPDATE rental_property SET published=FALSE WHERE id=7");
        checkProperty(page(creator, "promotion", 1, 8).path("posts").path("items").get(0), available, "NOT_LISTED");
        assertOfferConflict(creator, 71, "房源未上架、正在复核或出租对象已移除");
        db.update("UPDATE rental_property SET status='PENDING' WHERE id=7");
        checkProperty(page(creator, "promotion", 1, 8).path("posts").path("items").get(1), rented, "NOT_LISTED");
        db.update("UPDATE rental_property SET revision_number=2 WHERE id=7");
        checkProperty(page(creator, "promotion", 1, 8).path("posts").path("items").get(0), available, "UNIT_MISSING");
    }

    private void seedRooms(Account owner) {
        db.update("INSERT INTO verified_owner(id,identity_hash,legal_name) VALUES(1,SHA2(UUID(),256),'测试产权人')");
        db.update("""
                INSERT INTO rental_property(id,owner_user_id,verified_owner_id,rental_mode,address_key,status,published)
                VALUES(7,?,1,'ROOM',SHA2(UUID(),256),'APPROVED',TRUE)
                """, owner.id());
        db.update("INSERT INTO rental_unit(id,property_id,unit_code) VALUES(71,7,'A'),(72,7,'B'),(73,7,'C')");
        var snapshot = Map.of("input", Map.of("title", "文溪里", "district", "西湖区", "address", "仅供预约的门牌"),
                "units", List.of(Map.of("id", 71, "name", "东向次卧"), Map.of("id", 72, "name", "朝南主卧"),
                        Map.of("id", 73, "name", "河景次卧")));
        db.update("INSERT INTO property_revision(property_id,revision_number,snapshot_json) VALUES(7,1,?)",
                json.writeValueAsString(snapshot));
    }

    private long promote(Account creator, Account owner, long unitId, String title, String filename) throws Exception {
        var cooperation = body(send("POST", "/api/cooperations", offer(unitId), creator), 200);
        var id = cooperation.path("id").asLong();
        body(send("POST", "/api/cooperations/" + id + "/decision",
                Map.of("version", 0, "approve", true, "reason", "同意推广"), owner), 200);
        var picture = Files.readAllBytes(Path.of("../docs/designs/creator-workspace-assets", filename));
        var photo = filesService.upload(new MockMultipartFile("file", filename, "image/jpeg", picture),
                FilePurpose.PUBLIC_IMAGE, new FileActor(creator.id(), false));
        return body(send("POST", "/api/creator/posts", Map.of("title", title, "body", "记录这次实地看房的光线和动线。",
                "photoFileIds", List.of(photo.id()), "cooperationId", id), creator), 200).path("id").asLong();
    }

    private Map<String, Object> offer(long unitId) {
        return Map.of("unitId", unitId, "arrivalFen", 2000, "dealFen", 0, "expiresAt",
                Instant.now().plus(7, ChronoUnit.DAYS).toString(), "requestId", UUID.randomUUID());
    }

    private void assertOfferConflict(Account creator, long unitId, String message) throws Exception {
        var response = send("POST", "/api/cooperations", offer(unitId), creator);
        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(json.readTree(response.body()).path("message").asText()).isEqualTo(message);
    }

    private static String contentPath(String kind, int page, int size) {
        return "/api/creator/content?status=all&kind=" + kind + "&days=0&keyword=&page=" + page + "&size=" + size;
    }

    private JsonNode page(Account creator, String kind, int page, int size) throws Exception {
        return body(send("GET", contentPath(kind, page, size), null, creator), 200);
    }

    private static void checkProperty(JsonNode item, long postId, String reason) {
        assertThat(item.path("post").path("id").asLong()).isEqualTo(postId);
        var property = item.path("property");
        assertThat(property.path("available").isBoolean()).isTrue();
        assertThat(property.path("available").booleanValue()).isEqualTo(reason == null);
        if (reason == null) assertThat(property.path("unavailableReason").isNull()).isTrue();
        else assertThat(property.path("unavailableReason").asText()).isEqualTo(reason);
    }
}
