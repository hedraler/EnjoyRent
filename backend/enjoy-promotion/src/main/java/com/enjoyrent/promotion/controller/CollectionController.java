package com.enjoyrent.promotion.controller;

import com.enjoyrent.common.api.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.Listings;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.ranking.*;
import com.enjoyrent.promotion.service.CommunityPostService;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.Listing;
import java.util.*;
import java.time.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class CollectionController {
    private final BusinessStore db;
    private final TransactionTemplate tx;
    private final CommunityPostService posts;
    private final HomeRankQuery query;
    private final PostRankEvents rank;
    private final Listings listings;
    private final InternalClient client;
    private final ObjectMapper json;

    @GetMapping("/api/me/posts")
    public ApiResponse<PageResult<Post>> mine(Authentication auth,@RequestParam(defaultValue="1") int page,
                                               @RequestParam(defaultValue="12") int size) {
        return ApiResponse.success(posts.myPosts(BusinessActor.from(auth),page,size));
    }
    @PutMapping("/api/favorites/{id}")
    public ApiResponse<Void> add(@PathVariable long id,Authentication auth){
        var actor=BusinessActor.from(auth);
        listings.requirePost(id);
        return toggle(id,true,actor);
    }
    @DeleteMapping("/api/favorites/{id}")
    public ApiResponse<Void> remove(@PathVariable long id,Authentication auth){
        return toggle(id,false,BusinessActor.from(auth));
    }

    private ApiResponse<Void> toggle(long id,boolean enabled,BusinessActor actor){
        tx.executeWithoutResult(st->{
            var post=db.one("SELECT status FROM community_post WHERE id=? FOR UPDATE",id);
            if(enabled && (post==null || !"PUBLIC".equals(post.text("status"))))throw missing();
            if(post==null)return;
            int changed=enabled?db.update("""
                INSERT INTO post_favorite(user_id,post_id) SELECT ?,?
                WHERE NOT EXISTS(SELECT 1 FROM post_favorite WHERE user_id=? AND post_id=?)
                """,actor.userId(),id,actor.userId(),id)
                :db.update("DELETE FROM post_favorite WHERE user_id=? AND post_id=?",actor.userId(),id);
            if(changed>0)rank.changed(id);
        });
        return ApiResponse.success(null);
    }

    @GetMapping("/api/favorites")
    public ApiResponse<PageResult<Post>> favorites(Authentication auth,@RequestParam(defaultValue="1") int page,
                                                    @RequestParam(defaultValue="10") int size){
        PageResult.validate(page,size);
        long viewer=BusinessActor.from(auth).userId();
        var cards=new ArrayList<Post>();
        int total=0, offset=(page-1)*size;
        long before=Long.MAX_VALUE;
        for(;;){
            var batch=db.list("SELECT post_id FROM post_favorite WHERE user_id=? AND post_id<? ORDER BY post_id DESC LIMIT 250",
                    viewer,before).stream().map(r->r.number("post_id")).toList();
            var result=query.window(batch,null,Math.max(0,offset-total),size-cards.size(),viewer);
            cards.addAll(result.cards());
            total=Math.addExact(total,result.total());
            if(batch.size()<250)break;
            before=batch.getLast();
        }
        return ApiResponse.success(new PageResult<>(cards,page,size,total));
    }

    @GetMapping("/api/me/favorite-properties")
    public ApiResponse<PageResult<ObjectNode>> homes(Authentication auth,@RequestParam(defaultValue="1") int page,
                                                     @RequestParam(defaultValue="12") int size){
        PageResult.validate(page,size);
        long user=BusinessActor.from(auth).userId();
        List<ObjectNode> items=new ArrayList<>();
        long offset=(long)(page-1)*size,total=0;
        for(int start=0;;start+=100){
            var ids=db.list("""
                   SELECT property_id FROM property_post_favorite WHERE user_id=?
                   ORDER BY created_at DESC,property_id DESC LIMIT 100 OFFSET ?
                   """,user,start).stream().map(r->r.number("property_id")).toList();
            if(ids.isEmpty())break;
            Map<Long,Listing> current=new HashMap<>();
            for(Listing row:client.call("property","/internal/inventory/homes",new Display.Keys(ids),Listing[].class))
                if(row.visible())current.put(row.id(),row);
            for(long id:ids){
                var row=current.get(id);
                if(row==null)continue;
                if(total++<offset || items.size()>=size)continue;
                var snapshot=json.readTree(row.snapshot());
                var card=(ObjectNode)snapshot.get("input");
                card.put("id",id).put("version",row.version()).put("revisionNumber",row.revision())
                        .put("status","APPROVED").put("published",true).putPOJO("updatedAt",row.updated());
                for(var unit:snapshot.get("units"))((ObjectNode)unit).put("available",!row.occupied().contains(unit.get("id").asLong()));
                card.set("units",snapshot.get("units"));
                card.putArray("history");
                items.add(card);
            }
            if(ids.size()<100)break;
        }
        return ApiResponse.success(new PageResult<>(items,page,size,total));
    }

    @PostMapping("/internal/overview")
    public long[] overview(){
        InternalClient.require("user");
        if(!Delegation.actor().roles().contains("ADMIN"))throw forbidden();
        return new long[]{db.count("SELECT COUNT(*) FROM community_post WHERE status='PUBLIC'"),
            db.count("SELECT COUNT(*) FROM cooperation WHERE status='ACTIVE' AND expires_at>CURRENT_TIMESTAMP(3)")};
    }
}
