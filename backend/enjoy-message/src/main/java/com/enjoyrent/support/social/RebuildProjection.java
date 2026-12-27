package com.enjoyrent.support.social;

import com.enjoyrent.transport.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Component
@RequiredArgsConstructor
public class RebuildProjection {
    private final InternalClient client;
    private final SocialProjection target;
    private final TransactionTemplate tx;
    private boolean ready;
    @Scheduled(initialDelay=1100,fixedDelay=15000)
    public void rebuild() {
        if(ready)return;
        try {
            long cursor=0;
            for(;;){
                var homes=client.call("property","/internal/homes/page",new Display.Page(cursor,200),Display.Home[].class);
                tx.executeWithoutResult(s->{for(var h:homes)target.home(h);});
                if(homes.length<200)break;
                cursor=homes[homes.length-1].id();
            }
            cursor=0;
            for(;;){
                var comments=client.call("promotion","/internal/comments/page",new Display.Page(cursor,200),Display.Comment[].class);
                tx.executeWithoutResult(s->{for(var c:comments)target.comment(c);});
                if(comments.length<200)break;
                cursor=comments[comments.length-1].id();
            }
            var page=new Display.FollowPage(0,0,200);
            for(;;){
                var follows=client.call("promotion","/internal/follows/page",page,Display.Follow[].class);
                tx.executeWithoutResult(s->{for(var f:follows)target.follow(f);});
                if(follows.length<200)break;
                var last=follows[follows.length-1];
                page=new Display.FollowPage(last.from(),last.to(),200);
            }
            ready=true;
            log.info("Interaction projection ready");
        } catch(RuntimeException failure) {
            log.warn("Interaction projection waiting for sources: {}",failure.getClass().getSimpleName());
        }
    }
}
