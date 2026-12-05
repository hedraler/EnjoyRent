package com.enjoyrent.owner.workspace;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static com.enjoyrent.common.business.BusinessRules.bad;

/** 为房东意向浮窗生成独立的五分钟候选快照，同一次打开的搜索与翻页共用一份顺序。 */
@Service
public class OwnerIntentOptions {
    /** 候选项只暴露供本人选择的识别信息和排序时间。 */
    public record Option(long id, String name, String title, String description, Long photoFileId,
                         Instant activityAt, String bookingStatus) {
        boolean matches(String query) {
            String fields = name + " " + (title == null ? "" : title) + " " + description + " #" + id;
            return fields.toLowerCase(Locale.ROOT).contains(query);
        }
    }
    /** total 是当前搜索结果数，scopeTotal 是浮窗打开时的完整候选数。 */
    public record Options(UUID snapshotToken, List<Option> items, int page, int size, int total, int scopeTotal) {}
    private final BusinessStore db;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String prefix;

    /** 使用既有 Redis 命名空间隔离不同环境。 */
    public OwnerIntentOptions(BusinessStore db, StringRedisTemplate redis, ObjectMapper json,
                              @Value("${app.business-cache.redis-prefix}") String prefix) {
        this.db = db;
        this.redis = redis;
        this.json = json;
        this.prefix = prefix + "owner:intent-options:";
    }

    /** 仅首次打开读取主库，后续请求按账号、身份、类型和令牌读取原候选快照。 */
    public Options page(BusinessActor actor, boolean properties, UUID token, String query, int page, int size) {
        actor.require("OWNER");
        PageResult.validate(page, size);
        if (query.length() > 100) throw bad("搜索词最多100字");
        String key = prefix + actor.userId() + (properties ? ":property:" : ":tenant:scoped-chat:v2:");
        List<Option> options;
        if (token == null) {
            options = properties ? properties(actor.userId()) : tenants(actor.userId());
            token = UUID.randomUUID();
            redis.opsForValue().set(key + token, json.writeValueAsString(options), Duration.ofMinutes(5));
        } else {
            String stored = redis.opsForValue().get(key + token);
            if (stored == null) throw new ResponseStatusException(HttpStatus.GONE, "候选列表已过期，请重新读取");
            options = Arrays.asList(json.readValue(stored, Option[].class));
        }
        String q = query.strip().toLowerCase(Locale.ROOT);
        var matches = q.isEmpty() ? options : options.stream().filter(o -> o.matches(q)).toList();
        int from = Math.min(matches.size(), (page - 1) * size);
        return new Options(token, matches.subList(from, Math.min(matches.size(), from + size)), page, size, matches.size(), options.size());
    }

    /** 从房源出发，每套只取跨单元最近的一次预约状态变化，无预约者也能被选择。 */
    private List<Option> properties(long owner) {
        return db.list("""
                SELECT p.id, COALESCE(NULLIF(r.snapshot_json->>'$.input.community',''),NULLIF(r.snapshot_json->>'$.input.title',''),
                              CONCAT('房源 #',p.id)) name, r.snapshot_json->>'$.input.title' title,
                       COALESCE(r.snapshot_json->>'$.input.address','') address,
                       JSON_VALUE(r.snapshot_json,'$.input.photoFileIds[0]' RETURNING UNSIGNED) photo,
                       last_booking.status_changed_at, last_booking.status
                FROM rental_property p LEFT JOIN property_revision r ON r.property_id=p.id AND r.revision_number=p.revision_number
                LEFT JOIN LATERAL (SELECT b.status_changed_at,b.status FROM booking b
                        WHERE b.owner_user_id=p.owner_user_id AND b.property_id=p.id
                        ORDER BY b.status_changed_at DESC,b.id DESC LIMIT 1) last_booking ON TRUE
                WHERE p.owner_user_id=? ORDER BY last_booking.status_changed_at DESC,p.id DESC
                """, owner).stream().map(r -> new Option(r.number("id"), r.text("name"), r.text("title"), r.text("address"),
                        r.nullable("photo"), r.time("status_changed_at"), r.text("status"))).toList();
    }

    /** 按房东和租客各自的会话身份匹配，取双方实际发送的最后一条消息。 */
    private List<Option> tenants(long owner) {
        return db.list("""
                WITH tenants AS (SELECT tenant_user_id, MAX(created_at) last_intent FROM lease_intent
                        WHERE owner_user_id=? GROUP BY tenant_user_id),
                messages AS (SELECT t.tenant_user_id,m.id,m.created_at,
                        ROW_NUMBER() OVER (PARTITION BY t.tenant_user_id ORDER BY m.created_at DESC,m.id DESC) rn
                    FROM tenants t JOIN conversation c ON
                        (c.user_low=? AND c.low_scope='OWNER' AND c.user_high=t.tenant_user_id AND c.high_scope='PERSONAL')
                        OR (c.user_high=? AND c.high_scope='OWNER' AND c.user_low=t.tenant_user_id AND c.low_scope='PERSONAL')
                    JOIN consultation_message m ON m.conversation_id=c.id AND m.sender_user_id IN (?,t.tenant_user_id)
                    WHERE c.legacy_only=FALSE)
                SELECT t.tenant_user_id,COALESCE(NULLIF(pr.display_name,''),u.username) name,m.created_at
                FROM tenants t JOIN app_user u ON u.id=t.tenant_user_id LEFT JOIN user_profile pr ON pr.user_id=u.id
                LEFT JOIN messages m ON m.tenant_user_id=t.tenant_user_id AND m.rn=1
                ORDER BY m.created_at DESC,m.id DESC,t.last_intent DESC,t.tenant_user_id DESC
                """, owner, owner, owner, owner).stream()
                .map(r -> new Option(r.number("tenant_user_id"), r.text("name"), null, "", null, r.time("created_at"), null)).toList();
    }
}
