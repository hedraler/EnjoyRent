package com.enjoyrent.promotion.ranking;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 在独立测试 Redis 校验首页排名的分代发布、租约和失效恢复。每次测试使用唯一前缀。 */
class HomeRankStoreIT {
    /** 将旧代延迟写入、数据损坏和重建窗口放在同一轮，检查新一代不受影响。 */
    @Test
    void leasesTombstonesAndRecoveryUseGenerationBoundaries() {
        String host = System.getProperty("test.redis.host", "127.0.0.1");
        int port = Integer.parseInt(System.getProperty("test.redis.port", "16379"));
        if (!"127.0.0.1".equals(host) || port < 1 || port > 65535 || (port >= 17379 && port <= 17381)) {
            throw new IllegalArgumentException("首页排名测试只允许连接本机独立测试 Redis");
        }
        var connection = new LettuceConnectionFactory(host, port);
        connection.afterPropertiesSet();
        var redis=new StringRedisTemplate(connection);
        String prefix="enjoy-rent:rank-life-it:"+UUID.randomUUID()+":";
        String root=prefix+"{rec:home}:";
        var store=new HomeRankStore(redis,prefix);
        try {
            String first=UUID.randomUUID().toString(), stale=UUID.randomUUID().toString(), next=UUID.randomUUID().toString();
            assertThat(store.begin(first)).isTrue();
            assertThat(store.write(first,new HomeRankQuery.Entry(7,1,true,4))).isTrue();
            assertThat(store.publish(first,null)).isTrue();
            assertThat(redis.getExpire(root+"current")).isEqualTo(-1);
            assertThat(redis.getExpire(root+first+":versions")).isEqualTo(-1);
            // Adjacent versions deliberately exceed double precision.
            long version=9_007_199_254_740_993L;
            assertThat(store.write(null,new HomeRankQuery.Entry(7,version,false,0))).isTrue();
            assertThat(store.write(null,new HomeRankQuery.Entry(7,version-1,true,99))).isTrue();
            assertThat(store.write(null,new HomeRankQuery.Entry(7,version,true,99))).isTrue();
            assertThat(store.page("",0,60).ids()).isEmpty();
            assertThat(store.begin(stale)).isTrue();
            for (String key : new String[]{root+"stage",root+stale+":scores",root+stale+":versions"}) {
                assertThat(redis.getExpire(key)).isBetween(1795L,1800L);
                redis.expire(key,Duration.ofMillis(100));
            }
            await().atMost(Duration.ofSeconds(3)).until(() -> !redis.hasKey(root+stale+":versions"));
            assertThat(store.begin(next)).isTrue();
            assertThat(store.write(stale,new HomeRankQuery.Entry(7,version+2,true,10))).isFalse();
            assertThat(store.publish(stale,first)).isFalse();
            redis.delete(root+"current");
            assertThat(store.page("",0,60)).isNull();
            assertThat(store.publish(next,first)).isTrue();
            assertThat(redis.getExpire(root+first+":scores")).isBetween(595L,600L);
            assertThat(redis.getExpire(root+first+":versions")).isBetween(595L,600L);
            // Loss or wrong type of the active structure routes reads to fallback and permits a new build.
            redis.delete(root+next+":versions");
            redis.opsForValue().set(root+next+":versions","damaged");
            assertThat(store.page("",0,60)).isNull();
            String repaired=UUID.randomUUID().toString();
            assertThat(store.begin(repaired)).isTrue();
            assertThat(store.publish(repaired,next)).isTrue();
            assertThat(store.page("",0,60).generation()).isEqualTo(repaired);
            redis.opsForZSet().add(root+repaired+":scores","invalid-member",1);
            assertThat(store.page("",0,60)).isNull();
            assertThat(redis.hasKey(root+"current")).isFalse();
        } finally {
            try (var keys=redis.scan(ScanOptions.scanOptions().match(prefix+"*").count(50).build())) {
                while (keys.hasNext()) {
                    redis.delete(keys.next());
                }
            } finally {
                connection.destroy();
            }
        }
    }
}
