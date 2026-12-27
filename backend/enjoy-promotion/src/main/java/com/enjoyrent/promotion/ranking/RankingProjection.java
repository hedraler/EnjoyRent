package com.enjoyrent.promotion.ranking;

import com.enjoyrent.infrastructure.messaging.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class RankingProjection implements FactHandler {
    private final HomeRankStore store;
    private final HomeRankQuery query;
    private final PostIdBloom bloom;
    public boolean accepts(String source,String type){
        return source.equals("promotion") && (PostRankEvents.CREATED.equals(type)||PostRankEvents.CHANGED.equals(type));
    }
    public void apply(DomainOutbox.Fact event){
        if(!store.write(null,query.score(event.id())))throw new IllegalStateException("等待排行写入");
        if(event.type().equals(PostRankEvents.CREATED) && !bloom.confirm(event.id()))
            throw new IllegalStateException("等待帖子位图确认");
    }
}
