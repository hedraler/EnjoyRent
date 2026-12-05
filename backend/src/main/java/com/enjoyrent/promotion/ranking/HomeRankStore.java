package com.enjoyrent.promotion.ranking;

import com.enjoyrent.infrastructure.messaging.DomainOutbox;
import com.enjoyrent.infrastructure.messaging.RocketSubscription;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="app.phase3.enabled",havingValue="true")
public class HomeRankStore {
    private static final DefaultRedisScript<List> SCRIPT = new DefaultRedisScript<>();
    static {
        SCRIPT.setLocation(new ClassPathResource("cache/home-rank.lua"));
        SCRIPT.setResultType(List.class);
    }
    private final StringRedisTemplate redis;
    private final List<String> keys;
    record Slice(String generation, List<Long> ids) {}

    public HomeRankStore(StringRedisTemplate redis, @Value("${app.business-cache.redis-prefix:enjoy-rent:biz:v1:}") String prefix) {
        this.redis=redis;
        keys=List.of(prefix+"{rec:home}");
    }

    @SuppressWarnings("unchecked")
    private List<String> call(String... args) {
        return redis.execute(SCRIPT,keys,(Object[])args);
    }
    Slice page(String generation,int offset,int size) {
        var result = call("read",generation,String.valueOf(offset),String.valueOf(offset+size-1));
        if (result.isEmpty()) return null;
        return new Slice(result.getFirst(),result.stream().skip(1).map(Long::parseLong).toList());
    }
    boolean begin(String generation) { return !call("begin",generation).isEmpty(); }
    boolean publish(String generation, String lastPublished) {
        return !call("publish",generation,lastPublished==null?"":lastPublished).isEmpty();
    }
    boolean building(String generation) {
        return generation.equals(redis.opsForValue().get(keys.getFirst()+":stage"));
    }
    boolean write(String stage,HomeRankQuery.Entry e) {
        return !call(stage==null?"active-write":"stage-write",stage==null?"":stage,
                String.valueOf(e.id()),String.valueOf(e.version()),e.eligible()?"1":"0",Double.toString(e.score())).isEmpty();
    }

    @Bean
    @ConditionalOnProperty(name="app.phase3.rank.consumer-enabled",havingValue="true",matchIfMissing=true)
    RocketSubscription postRanking(DomainOutbox outbox, HomeRankQuery query,
            @Value("${app.phase3.rank.group:enjoy-rent-post-rank-v3}") String group) {
        return outbox.subscription(DomainOutbox.Channel.POST,"POST_CREATED || POST_RANK_CHANGED",group,"POST_RANK_APPLIED",
                event -> write(null,query.score(event.id())));
    }
}
