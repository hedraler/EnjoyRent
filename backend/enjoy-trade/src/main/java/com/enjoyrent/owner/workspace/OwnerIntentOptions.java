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

import com.enjoyrent.transport.*;
import com.enjoyrent.booking.service.TradeDirectory;
import java.util.*;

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
    private final TradeDirectory directory;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String prefix;

    /** 使用既有 Redis 命名空间隔离不同环境。 */
    public OwnerIntentOptions(BusinessStore db, StringRedisTemplate redis, ObjectMapper json,TradeDirectory directory,
                              @Value("${app.business-cache.redis-prefix}") String prefix) {
        this.directory=directory;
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

    private List<Option> properties(long owner) {
        var changes=new HashMap<Long,BusinessStore.Row>();
        for(var row:db.list("""
            SELECT * FROM (
              SELECT property_id,status,status_changed_at,
                 ROW_NUMBER() OVER (PARTITION BY property_id ORDER BY status_changed_at DESC,id DESC) rn
              FROM booking WHERE owner_user_id=?
            ) b WHERE rn=1
            """,owner))changes.put(row.number("property_id"),row);
        List<Option> result=new ArrayList<>();
        long after=0;
        while(true){
            var batch=directory.call("property","/internal/workspace/options",new Display.Page(after,250),Workspace.Option[].class);
            for(var p:batch){
                var last=changes.get(p.id());
                result.add(new Option(p.id(),p.name(),p.title(),p.address(),p.photo(),
                        last==null?null:last.time("status_changed_at"),last==null?null:last.text("status")));
                after=p.id();
            }
            if(batch.length<250)break;
        }
        result.sort(Comparator.comparing(Option::activityAt,Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Option::id,Comparator.reverseOrder()));
        return result;
    }

    private List<Option> tenants(long owner) {
        var tenants=db.list("""
            SELECT t.tenant_user_id,COALESCE(NULLIF(u.display_name,''),u.username) name,MAX(t.created_at) last_intent
            FROM lease_intent t JOIN trade_party u ON u.id=t.tenant_user_id WHERE t.owner_user_id=?
            GROUP BY t.tenant_user_id,u.display_name,u.username ORDER BY last_intent DESC,t.tenant_user_id DESC
            """,owner);
        var ids=tenants.stream().map(t->t.number("tenant_user_id")).toList();
        var last=new HashMap<Long,Workspace.LastContact>();
        for(int offset=0;offset<ids.size();offset+=250){
            var keys=new Display.Keys(ids.subList(offset,Math.min(offset+250,ids.size())));
            for(var contact:directory.call("message","/internal/workspace/contacts",keys,Workspace.LastContact[].class))
                last.put(contact.tenant(),contact);
        }
        return tenants.stream().map(t->{
            long id=t.number("tenant_user_id");
            var m=last.get(id);
            return new Option(id,t.text("name"),null,"",null,m==null?null:m.at(),null);
        }).sorted(Comparator.comparing(Option::activityAt,Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(o->last.containsKey(o.id())?last.get(o.id()).message():0L,Comparator.reverseOrder())).toList();
    }
}
