package com.enjoyrent.promotion.ranking;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Semaphore;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name="app.phase3.enabled",havingValue="true")
public class HomeFeed {
    private final HomeRankStore ranks;
    private final HomeRankQuery query;
    private final Cache<String,HomeRankStore.Slice> first = Caffeine.newBuilder().maximumSize(1)
            .expireAfterWrite(Duration.ofSeconds(5)).build();
    private final Semaphore fallbackSlots = new Semaphore(2);
    private long second;
    private int requests;

    public PageResult<Post> browse(int page,int size,BusinessActor viewer,LocalDateTime asOf) {
        PageResult.validate(page,size);
        int skip=(page-1)*size;
        long user=viewer==null?0:viewer.userId();
        HomeRankStore.Slice batch;
        try { batch=first.get("top",key -> ranks.page("",0,60)); }
        catch (DataAccessException unavailable) { return fallback(page,size,user,asOf); }
        if (batch==null) return fallback(page,size,user,asOf);
        var selected=new ArrayList<Post>(size);
        var seen=new HashSet<Long>();
        int offset=0;
        while (true) {
            var fresh=batch.ids().stream().filter(seen::add).toList();
            var eligible=query.eligible(fresh,asOf);
            int start=Math.min(skip,eligible.size());
            skip-=start;
            while (start<eligible.size() && selected.size()<size) {
                int end=Math.min(eligible.size(),start+size-selected.size());
                selected.addAll(query.cards(eligible.subList(start,end),user,asOf));
                start=end;
            }
            if (selected.size()==size || batch.ids().size()<60) break;
            offset+=60;
            try { batch=ranks.page(batch.generation(),offset,60); }
            catch (DataAccessException unavailable) { return fallback(page,size,user,asOf); }
            if (batch==null) return fallback(page,size,user,asOf);
        }
        return new PageResult<>(selected,page,size,query.count(asOf));
    }

    private synchronized boolean withinRate() {
        long now=System.nanoTime()/1_000_000_000L;
        if (second!=now) { second=now; requests=0; }
        return ++requests<=60;
    }
    private PageResult<Post> fallback(int page,int size,long viewer,LocalDateTime asOf) {
        if (!withinRate() || !fallbackSlots.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"首页查询繁忙，请稍后重试");
        }
        try {
            var ids=query.newest((page-1)*size,size,asOf);
            return new PageResult<>(query.cards(ids,viewer,asOf),page,size,query.count(asOf));
        } finally { fallbackSlots.release(); }
    }
}
