package com.enjoyrent.booking.service;

import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.Listing;
import com.enjoyrent.transport.Attribution.Source;
import com.enjoyrent.infrastructure.messaging.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.ObjectMapper;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 预检全部在本地交易开始前执行。交易库仅物化展示名与不可变的产权关系。 */
@Component
@RequiredArgsConstructor
public class TradeDirectory implements FactHandler {
    private final InternalClient rpc;
    private final JdbcTemplate jdbc;
    private final com.enjoyrent.common.business.DatabaseDialect dialect;
    private final ObjectMapper json;
    private PublicProfileSync profiles;
    private volatile boolean ready;
    @jakarta.annotation.PostConstruct
    public void init(){profiles=new PublicProfileSync(json,rpc,this::save);}
    @Scheduled(initialDelay=100,fixedDelay=12000)
    public void bootstrap(){
        profiles.bootstrap();
        if(ready)return;
        long after=0;
        while(true){
            var rows=jdbc.queryForList("SELECT id FROM trade_party WHERE id>? ORDER BY id LIMIT 250",Long.class,after);
            if(rows.isEmpty())return;
            owners(rows);
            after=rows.getLast();
            if(rows.size()<250){ready=true;break;}
        }
    }
    @Override public boolean accepts(String source,String type){return profiles.accepts(source,type);}
    @Override public void apply(DomainOutbox.Fact event){profiles.apply(event);}
    @Override public Runnable prepare(DomainOutbox.Fact event){
        var person=json.treeToValue(event.payload(),PublicIdentity.class);
        var owner=person.roles().contains("OWNER")?lookup(List.of(person.userId())):new PublicIdentity.Owner[0];
        return ()->{apply(event);saveAll(owner);};
    }
    private void save(PublicIdentity p){
        jdbc.update((dialect.postgres() ? """
            INSERT INTO trade_party(id,username,display_name,enabled,revision) VALUES(?,?,?,?,?)
            ON CONFLICT(id) DO UPDATE SET username=EXCLUDED.username, display_name=EXCLUDED.display_name, enabled=EXCLUDED.enabled, revision=EXCLUDED.revision WHERE EXCLUDED.revision>trade_party.revision
            """ : """
            INSERT INTO trade_party(id,username,display_name,enabled,revision) VALUES(?,?,?,?,?) AS v
            ON DUPLICATE KEY UPDATE username=IF(v.revision>trade_party.revision,v.username,trade_party.username),
             display_name=IF(v.revision>trade_party.revision,v.display_name,trade_party.display_name),
             enabled=IF(v.revision>trade_party.revision,v.enabled,trade_party.enabled),
             revision=GREATEST(trade_party.revision,v.revision)
            """),p.userId(),p.username(),p.displayName(),p.enabled(),p.revision());
    }
    private PublicIdentity.Owner[] lookup(List<Long> ids){
        return call("user","/internal/users/owners",new Display.Keys(ids),PublicIdentity.Owner[].class);
    }
    public void owners(List<Long> ids){saveAll(lookup(ids));}
    private void saveAll(PublicIdentity.Owner[] owners){
        for(var p:owners)jdbc.update((dialect.postgres() ? """
            INSERT INTO trade_owner(user_id,verified_owner_id) VALUES(?,?)
            ON CONFLICT(user_id) DO UPDATE SET verified_owner_id=EXCLUDED.verified_owner_id
            """ : """
            INSERT INTO trade_owner(user_id,verified_owner_id) VALUES(?,?) AS v
            ON DUPLICATE KEY UPDATE verified_owner_id=v.verified_owner_id
            """),p.userId(),p.verifiedId());
    }
    public boolean tenant(long user){
        var page=call("user","/internal/users/page",new PublicIdentity.Page(user-1,1),PublicIdentity[].class);
        return page.length==1 && page[0].userId()==user && page[0].enabled() && page[0].roles().contains("TENANT");
    }
    public void files(long user,List<Long> ids){
        if(ids!=null && !ids.isEmpty())call("user","/internal/files/check",
                new PublicIdentity.Attachment(ids,user,"LEASE_EVIDENCE"),Void.class);
    }
    public boolean related(Listing l,long who){
        if(l.owner()==who)return true;
        var links=lookup(List.of(who));
        saveAll(links);
        return Arrays.stream(links).anyMatch(p->Objects.equals(p.verifiedId(),l.ownerRef()));
    }
    public Listing home(long id){
        var rows=inventory("homes",new Display.Keys(List.of(id)),Listing[].class);
        if(rows.length!=1 || !rows[0].visible())throw missing();
        return rows[0];
    }
    public Listing[] units(List<Long> ids){
        return inventory("units",new Display.Keys(ids),Listing[].class);
    }
    public Listing unit(long id){
        var rows=units(List.of(id));
        if(rows.length!=1)throw missing();
        var l=rows[0];
        if(!l.visible())throw conflict("房源已下架");
        if(l.occupied().contains(id))throw conflict("该出租对象已经出租");
        for(var u:json.readTree(l.snapshot()).path("units")){
            if(u.path("id").asLong()==id)return l;
        }
        throw conflict("当前版本没有这个出租单元");
    }
    public Source attribution(long user,long unit,Source original){
        var result=call("promotion","/internal/attribution",new Attribution.Query(user,unit,original),
                Attribution.Decision.class);
        if(!result.valid())throw conflict("原推广授权已失效，请取消后重新预约");
        return result.source();
    }
    public <T>T inventory(String name,Object input,Class<T> result){
        return call("property","/internal/inventory/"+name,input,result);
    }
    public <T>T call(String service,String path,Object input,Class<T> result){
        if(TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("跨服务预检必须在交易事务外调用");
        return rpc.call(service,path,input,result);
    }
}
