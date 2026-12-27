package com.enjoyrent.promotion;

import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.Listing;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.promotion.ranking.*;
import com.enjoyrent.promotion.model.UnitUnavailableReason;
import tools.jackson.databind.ObjectMapper;
import java.util.*;
import java.sql.Timestamp;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 只持有公开展示版本和无敏感字段的产权关系。每次批量核对仍以房源服务为准。 */
@Component
@Slf4j
@RequiredArgsConstructor
public class Listings implements FactHandler {
    private final BusinessStore db;
    private final TransactionTemplate tx;
    private final InternalClient client;
    private final PostRankEvents rank;
    private final ObjectMapper json;
    private volatile boolean ready;

    @Scheduled(initialDelay=850,fixedDelay=10000)
    public void bootstrap(){
        if(ready)return;
        try{
            long offset=0;
            for(;;){
                var page=client.call("property","/internal/inventory/page",new Display.Page(offset,100),Listing[].class);
                for(var listing:page){
                    tx.executeWithoutResult(t->save(listing));
                    offset=listing.id();
                }
                if(page.length<100)break;
            }
            long last=0;
            for(;;){
                var page=client.call("user","/internal/users/page",new PublicIdentity.Page(last,250),PublicIdentity[].class);
                if(page.length==0)break;
                List<Long> ids=Arrays.stream(page).filter(u->u.roles().contains("OWNER")).map(PublicIdentity::userId).toList();
                if(!ids.isEmpty()){
                    var owners=client.call("user","/internal/users/owners",new Display.Keys(ids),PublicIdentity.Owner[].class);
                    tx.executeWithoutResult(t->Arrays.stream(owners).forEach(this::badge));
                }
                last=page[page.length-1].userId();
                if(page.length<250)break;
            }
            ready=true;
            log.info("Listing projection ready through {}",offset);
        }catch(RuntimeException e){log.warn("Listing projection not ready, will retry",e);}
    }

    public boolean accepts(String source,String type){
        return source.equals("property") && type.equals("HomeChanged")
                || source.equals("user") && type.equals("ProfileChanged");
    }
    public Runnable prepare(DomainOutbox.Fact fact){
        if("user".equals(fact.source())){
            PublicIdentity.Owner owner=client.call("user","/internal/users/owner",fact.id(),PublicIdentity.Owner.class);
            return ()->{
                badge(owner);
                for(var r:db.list("SELECT id FROM community_post WHERE author_user_id=? ORDER BY id",fact.id()))
                    rank.changed(r.number("id"));
            };
        }
        Listing[] rows=lookup(List.of(fact.id()));
        if(rows.length!=1 || rows[0].version()<fact.version())throw new IllegalStateException("等待最新房源版本");
        return ()->save(rows[0]);
    }
    public void apply(DomainOutbox.Fact fact){throw new IllegalStateException("需先读取权威快照");}

    private void badge(PublicIdentity.Owner owner) {
        if(owner.verifiedId()!=null)db.update((db.postgres() ? """
            INSERT INTO owner_badge VALUES(?,?)
            ON CONFLICT(user_id) DO UPDATE SET verified_owner_id=EXCLUDED.verified_owner_id
            """ : """
            INSERT INTO owner_badge VALUES(?,?) AS incoming
            ON DUPLICATE KEY UPDATE verified_owner_id=incoming.verified_owner_id
            """),owner.userId(),owner.verifiedId());
    }
    private void save(Listing h){
        db.update((db.postgres() ? """
            INSERT INTO listing_card(id,owner_user_id,verified_owner_id,version,revision_number,status,published,rental_mode,
               snapshot_json,updated_at) VALUES(?,?,?,-1,0,'HIDDEN',FALSE,?,'{}',?) ON CONFLICT(id) DO NOTHING
            """ : """
            INSERT INTO listing_card(id,owner_user_id,verified_owner_id,version,revision_number,status,published,rental_mode,
               snapshot_json,updated_at) VALUES(?,?,?,-1,0,'HIDDEN',FALSE,?,'{}',?) ON DUPLICATE KEY UPDATE id=id
            """),h.id(),h.owner(),h.ownerRef(),h.rentalMode(),Timestamp.from(h.updated()));
        int changed=db.update("""
            UPDATE listing_card SET version=?,revision_number=?,status=?,published=?,rental_mode=?,snapshot_json=?,updated_at=?
             WHERE id=? AND version<?
            """,h.version(),h.revision(),h.visible()?"APPROVED":"HIDDEN",h.visible(),h.rentalMode(),
            Objects.requireNonNullElse(h.snapshot(),"{}"),Timestamp.from(h.updated()),h.id(),h.version());
        if(changed==0)return;
        for(long id:h.units())db.update((db.postgres() ? """
            INSERT INTO unit_card VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET rented=EXCLUDED.rented
            """ : """
            INSERT INTO unit_card VALUES(?,?,?) AS incoming ON DUPLICATE KEY UPDATE rented=incoming.rented
            """),id,h.id(),h.occupied().contains(id));
        rank.propertyChanged(h.id());
    }

    private Listing[] lookup(List<Long> ids){
        return client.call("property","/internal/inventory/homes",new Display.Keys(ids),Listing[].class);
    }
    /** 只查当页去重后的房源，一次网络调用取得可公开字段和出租状态。 */
    public Map<Long,Listing> latest(List<Long> ids){
        if(ids.isEmpty())return Map.of();
        Map<Long,Listing> result=new HashMap<>();
        for(var listing:lookup(ids))result.put(listing.id(),listing);
        return result;
    }
    public Listing home(long id){
        if(id<=0)throw missing();
        var values=lookup(List.of(id));
        if(values.length!=1 || !values[0].visible())throw missing();
        return values[0];
    }
    public Set<Long> current(List<Long> ids){
        if(ids.isEmpty())return Set.of();
        var visible=new HashSet<Long>();
        for(int i=0;i<ids.size();i+=250){
            List<Long> batch=ids.subList(i,Math.min(ids.size(),i+250));
            var versions=visibleVersions(batch);
            for(var r:db.list("SELECT id,version FROM listing_card WHERE published AND id IN ("+
                    String.join(",",Collections.nCopies(batch.size(),"?"))+")",batch.toArray()))
                if(Objects.equals(versions.get(r.number("id")),r.number("version")))visible.add(r.number("id"));
        }
        return visible;
    }

    /** 一个请求内先按房源去重，再向房源服务核对当前公开版本。0 表示普通帖。 */
    public Map<Long,Long> verifiedPostHomes(List<Long> ids){
        if(ids.isEmpty())return Map.of();
        var posts=new HashMap<Long,Long>();
        var expected=new HashMap<Long,Long>();
        for(int i=0;i<ids.size();i+=1000){
            var part=ids.subList(i,Math.min(ids.size(),i+1000));
            var candidates=db.list("SELECT p.id,h.id home,h.version home_version "+ HomePostEligibility.FROM+
                    " WHERE p.id IN ("+String.join(",",Collections.nCopies(part.size(),"?"))+") AND "+
                    HomePostEligibility.ELIGIBLE,part.toArray());
            for(var row:candidates){
                Long home=row.nullable("home");
                posts.put(row.number("id"),home==null?0L:home);
                if(home!=null)expected.put(home,row.number("home_version"));
            }
        }
        if(!expected.isEmpty()){
            var current=visibleVersions(new ArrayList<>(expected.keySet()));
            posts.values().removeIf(id->id!=0 && !Objects.equals(expected.get(id),current.get(id)));
        }
        return posts;
    }
    private Map<Long,Long> visibleVersions(List<Long> ids){
        var versions=new HashMap<Long,Long>();
        for(int i=0;i<ids.size();i+=500){
            List<Long> batch=ids.subList(i,Math.min(ids.size(),i+500));
            for(long[] pair:client.call("property","/internal/homes/visibility",new Display.Keys(batch),long[][].class))
                versions.put(pair[0],pair[1]);
        }
        return versions;
    }
    public Set<Long> validPosts(List<Long> ids){
        return verifiedPostHomes(ids).keySet();
    }
    public void requirePost(long id){
        if(id<=0 || !validPosts(List.of(id)).contains(id))throw missing();
    }
    public void requireUnit(long unit){
        var local=db.one("SELECT u.property_id,p.version FROM unit_card u JOIN listing_card p ON p.id=u.property_id WHERE u.id=?",unit);
        if(local==null)throw missing();
        long id=local.number("property_id");
        var home=latest(List.of(id)).get(id);
        if(home==null || !home.visible())throw conflict(UnitUnavailableReason.NOT_LISTED.conflictMessage());
        var reason=UnitUnavailableReason.forSnapshot(json.readTree(home.snapshot()),unit,()->home.occupied().contains(unit));
        if(reason!=null)throw conflict(reason.conflictMessage());
        if(local.number("version")!=home.version())throw conflict("房源状态已变化，请刷新重试");
    }
}
