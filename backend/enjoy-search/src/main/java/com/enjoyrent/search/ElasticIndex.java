package com.enjoyrent.search;

import com.enjoyrent.transport.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.*;
import tools.jackson.databind.node.*;

/** Elasticsearch 9.6.0 HTTP JSON adapter. No redirects and no retries of partial batches. */
@Component
public final class ElasticIndex {
    private final HttpClient http=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(1)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;
    private final String basic;
    private final String prefix;
    private final String origin;
    private final int replicas;
    private final boolean reader;
    private static final Logger log=LoggerFactory.getLogger(ElasticIndex.class);

    public ElasticIndex(ServiceDirectory services,ObjectMapper json,@Value("${MS_ELASTIC_PASSWORD}") String password,
            @Value("${MS_ELASTIC_ORIGIN:http://127.0.0.1:29200}") String origin,
            @Value("${MS_ELASTIC_USER:}") String username,
            @Value("${MS_ELASTIC_REPLICAS:0}") int replicas,
            @Value("${ms.search.role:writer}") String role) {
        var uri=URI.create(origin);
        reader="reader".equals(role);
        boolean prod=services.env().equals("prod");
        boolean local=!prod && "127.0.0.1".equals(uri.getHost()) && "http".equals(uri.getScheme());
        if(uri.getHost()==null || (!"https".equals(uri.getScheme()) && !local) ||
                uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null || !uri.getPath().isEmpty()
                || replicas<0 || prod && replicas<1 || (reader || prod) && username.isBlank())
            throw new IllegalArgumentException("Invalid ES endpoint, account or replica policy");
        this.origin=origin;
        this.replicas=replicas;
        if(username.isBlank())username="erms_"+services.env();
        this.json=json;
        prefix="erms-"+services.env()+"-";
        basic="Basic "+Base64.getEncoder().encodeToString((username+":"+password).getBytes(StandardCharsets.UTF_8));
    }
    public String alias(String kind){
        if(!List.of("posts","units").contains(kind))throw new IllegalArgumentException();
        return prefix+kind;
    }
    public String name(String kind){return alias(kind)+"-"+UUID.randomUUID().toString().substring(0,12);}
    private String checked(String name){
        if(!name.matches(prefix+"(posts|units)(-[a-f0-9-]{12})?"))throw new IllegalArgumentException();
        return name;
    }
    public static ResponseStatusException unavailable(){
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"检索服务暂不可用，请稍后重试");
    }
    private JsonNode request(String method,String path,Object payload,boolean optional){
        if(reader && !"GET".equals(method) && !("POST".equals(method) && path.contains("/_search?")))
            throw unavailable();
        String trace=Delegation.trace();
        long start=System.nanoTime();
        int status=0;
        boolean batch=payload instanceof String;
        try {
            var builder=HttpRequest.newBuilder(URI.create(origin+"/"+path))
                .header("Authorization",basic).header("X-Opaque-Id",trace)
                .header("Content-Type",batch?"application/x-ndjson":"application/json")
                .timeout(Duration.ofSeconds(path.contains("_search")?3:12));
            var req=builder.method(method,payload==null?HttpRequest.BodyPublishers.noBody():
                    HttpRequest.BodyPublishers.ofString(batch?(String)payload:json.writeValueAsString(payload))).build();
            var reply=http.send(req,HttpResponse.BodyHandlers.ofByteArray());
            status=reply.statusCode();
            if(status==404 && optional)return null;
            var data=json.readTree(reply.body());
            if(status/100!=2){
                log.warn("ES request rejected class={}",data.path("error").path("type").asString("unknown"));
                throw unavailable();
            }
            if(data.path("timed_out").asBoolean(false) || data.path("_shards").path("failed").asInt(0)!=0)throw unavailable();
            return data;
        } catch(InterruptedException e){Thread.currentThread().interrupt();throw unavailable();}
        catch(IOException e){throw unavailable();}
        finally{log.info("request={} es={} {} status={} elapsedUs={}",trace,method,path,status,(System.nanoTime()-start)/1000);}
    }
    public void ensure(String generation){
        if(request("GET",checked(generation)+"/_mapping",null,true)!=null)return;
        Map<String,Object> fields=new TreeMap<>();
        for(String k:List.of("id","version","home","rent"))fields.put(k,Map.of("type","long"));
        for(String k:List.of("visible","promotion","picture","available"))fields.put(k,Map.of("type","boolean"));
        for(String k:List.of("province","city","district","mode"))fields.put(k,Map.of("type","keyword"));
        for(String k:List.of("title","body"))fields.put(k,Map.of("type","text","analyzer","cjk",
                "fields",Map.of("literal",Map.of("type","wildcard"))));
        fields.put("created",Map.of("type","date","format","epoch_millis"));
        var result=request("PUT",checked(generation),Map.of("settings",Map.of("number_of_shards",1,
                "number_of_replicas",replicas,"refresh_interval","1s"),"mappings",Map.of("dynamic","strict","properties",fields)),false);
        if(!result.path("acknowledged").asBoolean())throw unavailable();
    }
    public String active(String kind){
        var names=request("GET","_alias/"+alias(kind),null,true);
        if(names==null)return null;
        if(names.size()!=1)throw unavailable();
        return checked(names.propertyNames().iterator().next());
    }
    public void activate(String kind,String generation) {
        String prior=active(kind);
        if(generation.equals(prior))return;
        var actions=new ArrayList<Object>();
        if(prior!=null)actions.add(Map.of("remove",Map.of("index",prior,"alias",alias(kind),"must_exist",true)));
        actions.add(Map.of("add",Map.of("index",checked(generation),"alias",alias(kind),"is_write_index",true)));
        JsonNode result=request("POST","_aliases",Map.of("actions",actions),false);
        if(!result.path("acknowledged").asBoolean() || result.path("errors").asBoolean(false) ||
                !generation.equals(active(kind)))throw unavailable();
    }
    public List<Map<String,Object>> bulk(String name,List<Map<String,Object>> documents){
        if(documents.isEmpty())return List.of();
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("ES bulk is forbidden inside a database transaction");
        var body=new StringBuilder();
        for(var d:documents){
            var action=Map.of("index",Map.of("_id",d.get("id").toString(),
                    "version",Math.addExact(((Number)d.get("version")).longValue(),1L),"version_type","external"));
            body.append(json.writeValueAsString(action)).append('\n').append(json.writeValueAsString(d)).append('\n');
        }
        var batch=request("POST",checked(name)+"/_bulk",body.toString(),false);
        var items=batch.path("items");
        if(!items.isArray() || items.size()!=documents.size())throw unavailable();
        var success=new ArrayList<Map<String,Object>>();
        int i=0;
        for(JsonNode row:items){
            var result=row.path("index");
            var expected=documents.get(i++);
            if(!result.path("_id").asString().equals(expected.get("id").toString())
                    || !name.equals(result.path("_index").asString()))throw unavailable();
            int status=result.path("status").asInt(0);
            long version=Math.addExact(((Number)expected.get("version")).longValue(),1L);
            if(status/100==2 && result.path("_version").asLong(-1)==version &&
                    result.path("_shards").path("failed").asInt(0)==0){
                success.add(expected);
            }else if(status==409 && "version_conflict_engine_exception".equals(result.path("error").path("type").asString())){
                // A response may have been lost after a successful write. Never overwrite a divergent equal version.
                var existing=request("GET",checked(name)+"/_doc/"+expected.get("id"),null,false);
                if(existing.path("_version").asLong(-1)==version &&
                        json.writeValueAsString(new TreeMap<>(expected)).equals(json.writeValueAsString(
                                json.convertValue(existing.path("_source"),new tools.jackson.core.type.TypeReference<TreeMap<String,Object>>(){}))))
                    success.add(expected);
                // A newer version requires a fresh authoritative read on the next attempt.
            }else log.warn("ES bulk item rejected id={} kind={}",expected.get("id"),result.path("error").path("type").asString("-"));
        }
        return success;
    }
    public void refresh(String generation){request("POST",checked(generation)+"/_refresh",null,false);}
    public long count(String generation){
        return request("POST",checked(generation)+"/_count",Map.of("query",Map.of("match_all",Map.of())),false).get("count").asLong();
    }
    public JsonNode sample(String generation,long id){
        return request("GET",checked(generation)+"/_doc/"+id,null,false).get("_source");
    }
    public JsonNode find(String kind,ObjectNode query){
        // ES 原生请求缓存按分片刷新失效。只复用公开帖候选，仍逐次向来源方核验。
        String options=kind.equals("posts")?"&request_cache=true":"";
        var hits=request("POST",alias(kind)+"/_search?allow_partial_search_results=false"+options,query,false);
        log.info("request={} kind={} hits={} tookMs={}",Delegation.trace(),kind,
                hits.path("hits").path("hits").size(),hits.path("took").asLong());
        return hits.path("hits").path("hits");
    }
}
