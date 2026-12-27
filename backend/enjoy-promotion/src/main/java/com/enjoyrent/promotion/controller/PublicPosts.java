package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.ranking.HomeRankQuery;
import com.enjoyrent.transport.*;
import com.enjoyrent.infrastructure.checkpoint.VersionDigest;
import org.springframework.transaction.annotation.Isolation;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class PublicPosts {
    private final BusinessStore db;
    private final HomeRankQuery home;

    @PostMapping("/internal/search/window")
    public HomeRankQuery.Window window(@RequestBody Display.PostWindow request){
        InternalClient.require("search");
        var ids=request.candidates().stream().map(Display.VersionedPost::id).toList();
        var versions=request.candidates().stream().collect(Collectors.toMap(
                Display.VersionedPost::id,Display.VersionedPost::version));
        return home.window(ids,versions,request.skip(),request.take(),Delegation.actor().id());
    }

    public record Record(long id,long version,Post card){}
    /** 只读同一已提交快照。未公开行仍贡献版本，避免撤回在切换时丢失。 */
    @PostMapping("/internal/search/boundary")
    @Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ)
    public Display.IndexBoundary boundary() {
        InternalClient.require("search");
        long position=db.count("SELECT COALESCE(MAX(id),0) FROM domain_event_outbox");
        var versions=VersionDigest.measure(after -> db.list("""
                SELECT id object_id,rank_version version FROM community_post
                WHERE id>? ORDER BY id LIMIT 1024
                """, after));
        return new Display.IndexBoundary(position,versions);
    }

    @PostMapping("/internal/search/posts")
    @Transactional
    public List<Record> page(@RequestBody Display.Page page){
        InternalClient.require("search");
        if(page.limit()<=0 || page.limit()>250 || page.after()<0)throw bad("快照页无效");
        return data(db.list("SELECT id,rank_version FROM community_post WHERE id>? ORDER BY id LIMIT ?",
                page.after(),page.limit()),0);
    }
    @PostMapping("/internal/search/current")
    @Transactional
    public List<Record> live(@RequestBody Display.Keys keys){
        InternalClient.require("search");
        if(keys.ids().isEmpty())return List.of();
        return data(db.list("SELECT id,rank_version FROM community_post WHERE id IN ("+
                String.join(",",Collections.nCopies(keys.ids().size(),"?"))+") ORDER BY id",keys.ids().toArray()),Delegation.actor().id());
    }
    private List<Record> data(List<BusinessStore.Row> rows,long viewer){
        var cards=home.cards(rows.stream().map(r->r.number("id")).toList(),viewer,LocalDateTime.now(ZoneOffset.UTC))
                .stream().collect(Collectors.toMap(Post::id,p->p));
        return rows.stream().map(r->new Record(r.number("id"),r.number("rank_version"),cards.get(r.number("id")))).toList();
    }
}
