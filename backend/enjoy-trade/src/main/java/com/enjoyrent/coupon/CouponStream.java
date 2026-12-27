package com.enjoyrent.coupon;

import java.util.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import com.enjoyrent.infrastructure.cache.CacheMasterFence;
import org.springframework.dao.DataAccessResourceFailureException;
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
    // 核对许可后的连接仍可能发生切主。每条实际修改命令在同一段 Lua 内再核对进程与角色。
    private static final String GUARDED = CacheMasterFence.LUA_GUARD + """
            if not permitted(table.remove(ARGV, 1)) then
              return redis.error_reply('COUPON_PRIMARY_CHANGED')
            end
            """;
    private static final DefaultRedisScript<Long> ACK = new DefaultRedisScript<>(
            GUARDED + "return redis.call('XACK',KEYS[1],'issuers',ARGV[1])", Long.class);
    private static final DefaultRedisScript<String> PRIOR = new DefaultRedisScript<>(
            GUARDED + "return redis.call('HGET',KEYS[1],ARGV[1])", String.class);
    private static final DefaultRedisScript<String> GATE=script("gate",String.class);
    private static final DefaultRedisScript<List> RECLAIM=script("reclaim",List.class);
    /** 从应用资源读取 Lua 脚本，使用显式的返回类型进行反序列化。 */
    private static <T> DefaultRedisScript<T> script(String name,Class<T> type) {
        try {
            String lua = new ClassPathResource("coupon/" + name + ".lua").getContentAsString(StandardCharsets.UTF_8);
            return new DefaultRedisScript<>(GUARDED + lua, type);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
    private final StringRedisTemplate redis;
    private final String prefix;
    private final CacheMasterFence fence;
    private final String consumer=UUID.randomUUID().toString();
    private final Map<Long,String> cursors=new ConcurrentHashMap<>();
    /** 以部署环境的独立命名空间隔离所有活动。 */
    public CouponStream(StringRedisTemplate redis,CacheMasterFence fence,@Value("${app.coupons.redis-prefix:enjoy-rent:coupon:v1:}") String prefix){
        this.redis=redis;this.prefix=prefix;this.fence=fence;
    }
    String primary() {
        if (!fence.managed()) return ""; // 仅单机 test 配置
        return fence.current().orElseThrow(() -> new DataAccessResourceFailureException("领取入口等待主节点核验")).runId();
    }
    /** 将同一活动的元数据、库存、租客映射和队列放在同一哈希槽。 */
    public List<String> keys(long id){String b=prefix+"{"+id+"}:";return List.of(b+"meta",b+"stock",b+"tenants",b+"stream");}
    /** 使用字符串参数运行活动的原子操作。 */
    String gate(long id,Object... args){
        Object[] values = new Object[args.length + 1];
        values[0] = primary();
        for (int i=0; i<args.length; i++) values[i+1] = args[i].toString();
        return redis.execute(GATE, keys(id), values);
    }
    /** 读取该租客先前的受理编号。 */
    String prior(long id,long tenant){return redis.execute(PRIOR,List.of(keys(id).get(2)),primary(),Long.toString(tenant));}
    /** 校验并解码一条队列消息。 */
    record Meter(String state,Long stock,String claim){}
    private static final DefaultRedisScript<List> PAGE=script("gate",List.class);
    Map<Long,Meter> readPage(List<Long> ids,long tenant){
        Map<Long,Meter> result=new LinkedHashMap<>();
        if(ids.isEmpty())return result;
        try{
            var keys=ids.stream().flatMap(id->keys(id).stream()).toList();
            var rows=redis.execute(PAGE,keys,primary(),"meters",Long.toString(tenant));
            if(rows!=null && rows.size()==ids.size()){
                for(int i=0;i<ids.size();i++){
                    String[] pieces=rows.get(i).toString().split("[|]",-1);
                    result.put(ids.get(i),new Meter(pieces[0],pieces[1].isEmpty()?null:Long.valueOf(pieces[1]),
                            pieces[2].isEmpty()?null:pieces[2]));
                }
            }
        }catch(org.springframework.dao.DataAccessException unavailable){
            result.clear();
        }
        for(long id:ids)result.putIfAbsent(id,new Meter("PAUSED",null,null));
        return result;
    }

    private Task task(MapRecord<String,Object,Object> r) {
        var v=r.getValue();return new Task(r.getId().getValue(),UUID.fromString(v.get("claimId").toString()),
                Long.parseLong(v.get("campaignId").toString()),Long.parseLong(v.get("tenantId").toString()),
                Long.parseLong(v.get("version").toString()),Long.parseLong(v.get("acceptedAt").toString()));
    }
    /** 复用单次扫描的多数许可，两个非阻塞读取均在主节点原子核验。 */
    List<Task> fresh(long id,int limit,String primary){
        return receive(id,primary,"fresh","0",limit);
    }
    List<Task> reclaim(long id,long idle,int limit,String primary){
        return receive(id,primary,"reclaim",Long.toString(idle),limit);
    }
    private List<Task> receive(long id,String primary,String mode,String idle,int limit){
        var result=redis.execute(RECLAIM,List.of(keys(id).get(3)),primary,consumer,idle,
                cursors.getOrDefault(id,"0-0"),Integer.toString(limit),mode);
        if(result==null || result.isEmpty())return List.of();
        if ("reclaim".equals(mode)) cursors.put(id,result.getFirst().toString());
        var rows=new ArrayList<Task>();
        for(int i=1;i<result.size();i++){var p=result.get(i).toString().split("\\|");
            rows.add(new Task(p[0],UUID.fromString(p[1]),Long.parseLong(p[2]),Long.parseLong(p[3]),Long.parseLong(p[4]),Long.parseLong(p[5])));}
        return rows;
    }
    /** 成功提交后只确认原消息，保留队列记录。 */
    void ack(long id,Task t){redis.execute(ACK,List.of(keys(id).get(3)),primary(),t.entry());}
    /** 暂停入口后读取完整受理历史，至少需要一个独立计数佐证队列未截断。 */
    List<Task> retained(long id,long version){
        String run = primary();
        var k=keys(id);if(!Boolean.TRUE.equals(redis.hasKey(k.get(3))))throw unavailable();
        long n=redis.opsForStream().size(k.get(3));
        Object seq=redis.opsForHash().get(k.get(0),"accepted");Object epoch=redis.opsForHash().get(k.get(2),"_version");
        boolean hasSeq=seq!=null, hasMap=epoch!=null;
        if((!hasSeq&&!hasMap) || (hasSeq&&!String.valueOf(n).equals(seq.toString())) ||
              (hasMap&&(!epoch.toString().equals(String.valueOf(version)) || redis.opsForHash().size(k.get(2))!=n+1)))throw unavailable();
        var rows=redis.opsForStream().range(k.get(3),Range.unbounded());
        if(rows==null||rows.size()!=n||!run.equals(primary()))throw unavailable();
        return rows.stream().map(this::task).toList();
    }
    /** 证据不足时返回可重试的暂停响应。 */
    static org.springframework.web.server.ResponseStatusException unavailable(){
        return new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "领取入口暂缓，库存与受理记录需核对，请稍后重试");
    }
}
