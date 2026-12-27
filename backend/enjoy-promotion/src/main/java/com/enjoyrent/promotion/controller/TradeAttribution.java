package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.promotion.service.PromotionContextService;
import com.enjoyrent.promotion.service.PromotionSourceService;
import com.enjoyrent.transport.Attribution.*;
import com.enjoyrent.transport.InternalClient;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class TradeAttribution {
    private final BusinessStore db;
    private final PromotionSourceService sources;
    private final PromotionContextService context;

    @PostMapping("/internal/attribution")
    @Transactional(readOnly=true)
    public Decision attribution(@RequestBody Query q){
        InternalClient.require("trade");
        Source s=q.original();
        if(s==null)return new Decision(sources.source(q.unit(),q.tenant()),true);
        boolean match=db.count("""
            SELECT COUNT(*) FROM promotion_touch t JOIN cooperation c ON c.id=t.cooperation_id
            WHERE t.id=? AND t.tenant_user_id=? AND t.unit_id=? AND t.post_id=? AND c.id=? AND c.creator_user_id=?
              AND c.unit_id=t.unit_id AND c.arrival_fen=? AND c.deal_fen=? AND c.rules_version=?
            """,s.touchId(),q.tenant(),q.unit(),s.postId(),s.cooperationId(),s.creatorUserId(),
                    s.arrivalFen(),s.dealFen(),s.rulesVersion())==1;
        return new Decision(s,match && sources.stillValid(s,context.findUnit(q.unit())));
    }
}
