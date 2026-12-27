package com.enjoyrent.search;

import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.Listing;
import java.time.*;
import java.text.Normalizer;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.*;

@Component @RequiredArgsConstructor
public class SearchSources {
    public record Post(long id,long version,JsonNode card){}
    public record Window(int total,List<JsonNode> cards){}
    public Window window(Display.PostWindow request){
        var result=client.call("promotion","/internal/search/window",request,Window.class);
        if(result==null || result.total()<0 || result.total()>request.candidates().size() || result.cards()==null ||
                result.cards().size()!=Math.min(request.take(),Math.max(0,result.total()-request.skip())))
            throw ElasticIndex.unavailable();
        // Check that the returned IDs form an ordered subset of the ES hits.
        var refs=request.candidates().iterator();
        for(var card:result.cards()){
            long id=card.path("id").asLong();
            boolean found=false;
            while(refs.hasNext())if(refs.next().id()==id){found=true;break;}
            if(!found)throw ElasticIndex.unavailable();
        }
        return result;
    }
    public record Batch(long last,int objects,List<Map<String,Object>> docs){}
    private final InternalClient client;
    private final ObjectMapper json;
    public static String normalize(String text){
        return Normalizer.normalize(text,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
    public static String city(String city){return city.trim().replaceFirst("市$","");}
    public Post[] posts(List<Long> ids){
        return client.call("promotion","/internal/search/current",new Display.Keys(ids),Post[].class);
    }
    public Listing[] listings(List<Long> ids){
        return client.call("property","/internal/inventory/homes",new Display.Keys(ids),Listing[].class);
    }
    public Display.IndexBoundary boundary(String kind) {
        String service=switch (kind) {
            case "units" -> "property";
            case "posts" -> "promotion";
            default -> throw new IllegalArgumentException("未知索引类型");
        };
        return client.call(service,"/internal/search/boundary",Map.of(),Display.IndexBoundary.class);
    }

    public Batch page(String kind,long after,int limit){
        var p=new Display.Page(after,limit);
        return kind.equals("posts") ? postDocs(client.call("promotion","/internal/search/posts",p,Post[].class))
                : unitDocs(client.call("property","/internal/inventory/page",p,Listing[].class));
    }
    public Batch current(String kind,long id){
        return kind.equals("posts")?postDocs(posts(List.of(id))):unitDocs(listings(List.of(id)));
    }
    public Listing[] homesAfter(long after) {
        return client.call("property","/internal/inventory/page",new Display.Page(after,50),Listing[].class);
    }
    private Map<String,Object> doc(long id,long version,boolean visible){
        var d=new TreeMap<String,Object>();
        d.put("id",id); d.put("version",version); d.put("visible",visible);
        return d;
    }
    private void location(Map<String,Object> d,JsonNode data) {
        d.put("province",data.path("province").asString(""));
        d.put("city",city(data.path("city").asString("")));
        d.put("district",data.path("district").asString(""));
        d.put("mode",data.path("rentalMode").asString(""));
    }
    private Batch postDocs(Post[] rows){
        List<Map<String,Object>> docs=new ArrayList<>();
        long last=0;
        for(var row:rows){
            last=row.id();
            JsonNode p=row.card();
            boolean exists=p!=null && p.isObject();
            var d=doc(last,row.version(),exists);
            if(exists){
                d.put("title",normalize(p.path("title").asString()));
                d.put("body",normalize(p.path("body").asString()));
                d.put("created",Instant.parse(p.get("createdAt").asString()).toEpochMilli());
                d.put("picture",!p.path("photoFileIds").isEmpty());
                d.put("promotion",p.path("cardActive").asBoolean(false));
                if(p.path("propertyId").isNumber())d.put("home",p.get("propertyId").asLong());
                if(p.path("monthlyRentFen").isNumber())d.put("rent",p.get("monthlyRentFen").asLong());
                location(d,p);
            }
            docs.add(d);
        }
        return new Batch(last,rows.length,docs);
    }
    private Batch unitDocs(Listing[] rows){
        List<Map<String,Object>> docs=new ArrayList<>();
        long last=0;
        for(var row:rows){
            last=row.id();
            var raw=row.visible()?json.readTree(row.snapshot()):json.createObjectNode();
            var input=raw.path("input");
            var current=new HashMap<Long,JsonNode>();
            for(var u:raw.path("units"))current.put(u.get("id").asLong(),u);
            for(long uid:row.units()){
                var unit=current.get(uid);
                var d=doc(uid,row.version(),unit!=null);
                d.put("home",last);
                if(unit!=null){
                    d.put("available",!row.occupied().contains(uid));
                    d.put("title",normalize(input.path("title").asString("")));
                    d.put("body",normalize(String.join(" ",input.path("community").asString(""),
                            input.path("description").asString(""),unit.path("name").asString(""),
                            unit.path("details").path("description").asString(""),input.path("district").asString(""))));
                    d.put("rent",unit.path("monthlyRentFen").asLong());
                    d.put("created",row.updated().toEpochMilli());
                    location(d,input);
                }
                docs.add(d);
            }
        }
        return new Batch(last,rows.length,docs);
    }
}
