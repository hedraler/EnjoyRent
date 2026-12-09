package com.enjoyrent.coupon;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import static com.enjoyrent.coupon.Coupons.*;

/** 访问同一活动的 Redis 键与消费组。保留已确认的任务供丢键后核对。 */
@Component
public class CouponStream {
    private static final DefaultRedisScript<String> GATE=script("gate",String.class);
    private static final DefaultRedisScript<List> RECLAIM=script("reclaim",List.class);
    /** 从应用资源读取 Lua 脚本，使用显式的返回类型进行反序列化。 */
    private static <T> DefaultRedisScript<T> script(String name,Class<T> type) {
        var s=new DefaultRedisScript<T>();s.setLocation(new ClassPathResource("coupon/"+name+".lua"));s.setResultType(type);return s;
    }
    private final StringRedisTemplate redis;
    private final String prefix;
    private final String consumer=UUID.randomUUID().toString();
    private final Map<Long,String> cursors=new ConcurrentHashMap<>();
    /** 以部署环境的独立命名空间隔离所有活动。 */
    public CouponStream(StringRedisTemplate redis,@Value("${app.coupons.redis-prefix:enjoy-rent:coupon:v1:}") String prefix){
        this.redis=redis;this.prefix=prefix;
    }
    /** 将同一活动的元数据、库存、租客映射和队列放在同一哈希槽。 */
    public List<String> keys(long id){String b=prefix+"{"+id+"}:";return List.of(b+"meta",b+"stock",b+"tenants",b+"stream");}
    /** 使用字符串参数运行活动的原子操作。 */
    String gate(long id,Object... args){return redis.execute(GATE,keys(id),Arrays.stream(args).map(Object::toString).toArray());}
    /** 读取该租客先前的受理编号。 */
    String prior(long id,long tenant){Object v=redis.opsForHash().get(keys(id).get(2),Long.toString(tenant));return v==null?null:v.toString();}
    /** 校验并解码一条队列消息。 */
    private Task task(MapRecord<String,Object,Object> r) {
        var v=r.getValue();return new Task(r.getId().getValue(),UUID.fromString(v.get("claimId").toString()),
                Long.parseLong(v.get("campaignId").toString()),Long.parseLong(v.get("tenantId").toString()),
                Long.parseLong(v.get("version").toString()),Long.parseLong(v.get("acceptedAt").toString()));
    }
    /** 通过 XREADGROUP 领取尚未分派的新任务。 */
    List<Task> fresh(long id,int limit){
        var messages=redis.opsForStream().read(Consumer.from("issuers",consumer),StreamReadOptions.empty().count(limit),
                StreamOffset.create(keys(id).get(3),ReadOffset.lastConsumed()));
        return messages==null?List.of():messages.stream().map(this::task).toList();
    }
    /** 通过 XAUTOCLAIM 接管空闲任务，每个活动独立推进扫描游标。 */
    List<Task> reclaim(long id,long idle,int limit){
        var result=redis.execute(RECLAIM,List.of(keys(id).get(3)),consumer,Long.toString(idle),cursors.getOrDefault(id,"0-0"),Integer.toString(limit));
        if(result==null || result.isEmpty())return List.of();
        cursors.put(id,result.getFirst().toString());var rows=new ArrayList<Task>();
        for(int i=1;i<result.size();i++){var p=result.get(i).toString().split("\\|");
            rows.add(new Task(p[0],UUID.fromString(p[1]),Long.parseLong(p[2]),Long.parseLong(p[3]),Long.parseLong(p[4]),Long.parseLong(p[5])));}
        return rows;
    }
    /** 成功提交后只确认原消息，保留队列记录。 */
    void ack(long id,Task t){redis.opsForStream().acknowledge(keys(id).get(3),"issuers",t.entry());}
    /** 暂停入口后读取完整受理历史，至少需要一个独立计数佐证队列未截断。 */
    List<Task> retained(long id,long version){
        var k=keys(id);if(!Boolean.TRUE.equals(redis.hasKey(k.get(3))))throw unavailable();
        long n=redis.opsForStream().size(k.get(3));
        Object seq=redis.opsForHash().get(k.get(0),"accepted");Object epoch=redis.opsForHash().get(k.get(2),"_version");
        boolean hasSeq=seq!=null, hasMap=epoch!=null;
        if((!hasSeq&&!hasMap) || (hasSeq&&!String.valueOf(n).equals(seq.toString())) ||
              (hasMap&&(!epoch.toString().equals(String.valueOf(version)) || redis.opsForHash().size(k.get(2))!=n+1)))throw unavailable();
        var rows=redis.opsForStream().range(k.get(3),Range.unbounded());
        if(rows==null||rows.size()!=n)throw unavailable();
        return rows.stream().map(this::task).toList();
    }
    /** 证据不足时返回可重试的暂停响应。 */
    static org.springframework.web.server.ResponseStatusException unavailable(){
        return new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "领取入口暂缓，库存与受理记录需核对，请稍后重试");
    }
}
