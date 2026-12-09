package com.enjoyrent.coupon;

import com.enjoyrent.common.business.BusinessStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;
import java.util.List;
import static com.enjoyrent.coupon.Coupons.*;

/** 按活动读取新任务并接管超时未确认的任务。领取成功后的唯一外部操作是确认当前消息。 */
@Component
@Slf4j
public class CouponWorker {
    private final CouponStream stream;
    private final CouponIssuer issuer;
    private final BusinessStore db;
    private final boolean enabled;
    private final long idleMs;
    private long afterId;
    private final long delayMs;
    private ScheduledExecutorService executor;

    /** 注入事务服务与消费策略，测试可以关闭调度并手动驱动每个批次。 */
    public CouponWorker(CouponStream stream,CouponIssuer issuer,BusinessStore db,
            @Value("${app.coupons.worker-enabled:true}") boolean enabled,
            @Value("${app.coupons.reclaim-idle-ms:30000}") long idleMs,
            @Value("${app.coupons.poll-delay-ms:400}") long delayMs) {
        this.stream=stream;this.issuer=issuer;this.db=db;this.enabled=enabled;this.idleMs=idleMs;this.delayMs=delayMs;
    }

    /** 独立于预约和消息中间件的开关，定期读取本模块的 Stream。 */
    @PostConstruct void start() {
        if(!enabled) return;
        executor=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("coupon-issuer").factory());
        executor.scheduleWithFixedDelay(()->{
            try {poll();} catch(RuntimeException e) {log.warn("优惠券任务扫描暂缓",e);}
        },delayMs,delayMs,TimeUnit.MILLISECONDS);
    }
    /** 应用关闭后停止读取，未确认的任务可由其他实例接管。 */
    @PreDestroy void close() {if(executor!=null) executor.shutdownNow();}

    /** 循环遍历已发布的活动，包含已经停止但仍可能有受理任务的活动。 */
    public void poll() {
        if(!enabled) return;
        var campaigns=db.list("SELECT id FROM coupon_campaign WHERE status IN ('OPEN','STOPPED') AND id>? ORDER BY id LIMIT 32",afterId);
        for(var c:campaigns) {
            afterId=c.number("id");
            try { batch(afterId,idleMs,32); }
            catch(RuntimeException e) {log.warn("优惠券活动 {} 消费暂缓",afterId,e);}
        }
        if(campaigns.size()<32) afterId=0;
    }

    /** 先处理待确认队列，再取新受理任务。每条记录单独提交。 */
    public void batch(long campaign,long idle,int limit) {
        consume(campaign,stream.reclaim(campaign,idle,limit));
        consume(campaign,stream.fresh(campaign,limit));
    }

    /** 未知提交结果或网络失败时保留待确认记录，由下一次重投核对。 */
    private void consume(long campaign,List<Task> tasks) {
        for(Task t:tasks) {
            try {
                if(t.campaignId()!=campaign) throw new IllegalStateException("任务与活动队列不一致");
                Outcome outcome=issuer.issue(t);
                if(outcome.status().equals("SUCCESS")) stream.ack(campaign,t);
                else if(!"OK".equals(stream.gate(campaign,"reject",t.tenantId(),t.claimId(),t.entry(),outcome.returnStock()?1:0)))
                    throw CouponStream.unavailable();
            } catch(RuntimeException e) {log.warn("优惠券领取 {} 暂不确认，将核对持久结果",t.claimId(),e);}
        }
    }
}
