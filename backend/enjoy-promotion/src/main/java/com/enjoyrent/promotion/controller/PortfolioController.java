package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.transport.*;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class PortfolioController {
    private final BusinessStore db;
    @PostMapping("/internal/portfolio")
    @Transactional(readOnly=true)
    public Portfolio samples(@RequestBody Portfolio.Query query) {
        InternalClient.require("user");
        long user=Delegation.current().actor().id();
        if(user<=0)throw forbidden();
        PageResult.validate(query.page(),query.size());
        String from=(db.postgres() ? """
                FROM community_post WHERE author_user_id=? AND status='PUBLIC' AND cooperation_id IS NULL
                AND POSITION(? IN title)>0 AND (CAST(? AS bigint) IS NULL OR id=?)
                """ : """
                FROM community_post WHERE author_user_id=? AND status='PUBLIC' AND cooperation_id IS NULL
                AND POSITION(? IN title)>0 AND (? IS NULL OR id=?)
                """);
        var rows=db.list("SELECT id,title,body,photo_ids_json,created_at "+from+" ORDER BY id DESC LIMIT ? OFFSET ?",
                user,query.search(),query.id(),query.id(),query.size(),(query.page()-1)*query.size());
        return new Portfolio(rows.stream().map(p->new Portfolio.Sample(p.number("id"),p.text("title"),p.text("body"),
                p.text("photo_ids_json"),p.time("created_at"))).toList(),
                db.count("SELECT COUNT(*) "+from,user,query.search(),query.id(),query.id()));
    }
}
