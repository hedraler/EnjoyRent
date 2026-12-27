package com.enjoyrent.search;

import com.enjoyrent.common.api.ApiResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.beans.factory.annotation.Autowired;
import com.enjoyrent.common.business.*;
import com.enjoyrent.common.security.BusinessActor;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** The caller never selects a physical table, index, model, environment or search plan. */
@RestController
@ConditionalOnProperty(name="ms.semantic.enabled",havingValue="true")
public class SemanticController {
    public record Region(String city,String district){}
    public record Context(long generation,long regionVersion,String model,String template,int dimensions,
                          boolean ready,List<Region> regions,boolean jointRead){}
    /** Restricted public search labels only. The caller cannot supply a second set of filters. */
    public record Keyword(String text,String sort) {
        private static final Set<String> TAGS=Set.of("整租","分间","安静","允许养猫","独卫","阳台","地铁",
                "采光","朝南","绿地","通勤","书桌","宽敞","客厅","电梯","开间","可租房源");
        void validate() {
            if(text==null || text.isBlank() || text.length()>80 || sort==null
                    || !Set.of("relevance","rentAsc").contains(sort))
                throw bad("关键词参数无效");
            var words=Arrays.asList(text.split(" ",-1));
            if(!TAGS.containsAll(words) || Set.copyOf(words).size()!=words.size())
                throw bad("搜索仅接受公开条件标签");
        }
        @Override public String toString(){return "[verified search labels]";}
    }
    public record Ask(long generation,String model,String template,List<Float> vector,String city,String district,
                      String rentalMode,Long minRentFen,Long maxRentFen,Long target,List<Long> exclude,
                      List<Long> keywordIds,int limit,Keyword keyword){
        public Ask(long generation,String model,String template,List<Float> vector,String city,String district,
                   String rentalMode,Long minRentFen,Long maxRentFen,Long target,List<Long> exclude,
                   List<Long> keywordIds,int limit){
            this(generation,model,template,vector,city,district,rentalMode,minRentFen,maxRentFen,
                    target,exclude,keywordIds,limit,null);
        }
        @Override public String toString(){return "[semantic request]";}
    }
    public record Hit(long unitId,long revision,String docKey,double distance){}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Candidates(long generation,List<Hit> hits,Map<Long,String> keys,
                             List<SearchController.Candidate> keywords){
        Candidates(long generation,List<Hit> hits,Map<Long,String> keys){this(generation,hits,keys,null);}
    }

    private final AssistantCandidates source;

    private final TransactionTemplate read;
    private final BusinessStore db;
    private final AssistantReadGate permits;
    private final String slot,plan,environment;
    private final int scanLimit,ef,exactFilterCap;

    SemanticController(BusinessStore db,PlatformTransactionManager transactions,
            String environment,String slot,String plan,int concurrency,int scanLimit,int ef,int exactFilterCap){
        this(db,transactions,environment,slot,plan,concurrency,scanLimit,ef,exactFilterCap,null,false);
    }

    @Autowired
    public SemanticController(BusinessStore db,PlatformTransactionManager transactions,
            @Value("${MS_ENV}") String environment,@Value("${ms.semantic.slot}") String slot,
            @Value("${ms.semantic.plan}") String plan,@Value("${ms.semantic.max-concurrent}") int concurrency,
            @Value("${ms.semantic.scan-limit}") int scanLimit,@Value("${ms.semantic.ef-search}") int ef,
            @Value("${ms.semantic.exact-filter-cap}") int exactFilterCap,
            AssistantCandidates source,@Value("${ms.semantic.joint-read:true}") boolean jointRead) {
        this.source=jointRead ? Objects.requireNonNull(source) : null;
        if(!db.postgres() || !Set.of("shadow","active").contains(slot) ||
                !Set.of("exact","float32","half").contains(plan) || concurrency<1 || concurrency>64 ||
                scanLimit<1 || scanLimit>100000 || ef<1 || ef>1000 || exactFilterCap<0 || exactFilterCap>10000)
            throw new IllegalArgumentException("Invalid semantic configuration");
        this.db=db;
        this.environment=environment;
        this.slot=slot;
        this.plan=plan;
        this.scanLimit=scanLimit;
        this.ef=ef;
        this.exactFilterCap=exactFilterCap;
        permits=new AssistantReadGate(concurrency, 240);
        read=new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setTimeout(3);
    }

    private BusinessStore.Row generation(){
        return db.one("""
            SELECT g.* FROM semantic.generation g JOIN semantic.active_generation a USING(generation)
            WHERE a.slot=? AND g.environment=? AND g.phase='READY' AND g.scanned
            """,slot,environment);
    }

    @GetMapping("/api/rent-assistant/vector-context")
    public ApiResponse<Context> context(Authentication auth){
        BusinessActor.from(auth).require("TENANT");
        if(!permits.enter())throw ElasticIndex.unavailable();
        try{
            return ApiResponse.success(read.execute(status->{
                var gen=generation();
                if(gen==null)return new Context(0,0,VectorFormat.MODEL,VectorFormat.TEMPLATE,VectorFormat.DIM,false,List.of(),false);
                long id=gen.number("generation");
                var regions=db.list("""
                    SELECT DISTINCT city,district FROM semantic.region WHERE generation=? AND units>0
                    ORDER BY city,district LIMIT 4097
                    """,id);
                if(regions.size()>4096)throw ElasticIndex.unavailable();
                long updates=db.one("SELECT COALESCE(SUM(changes),0) AS n FROM semantic.region WHERE generation=?",id).number("n");
                return new Context(id,gen.number("region_version")+updates,gen.text("model"),gen.text("template"),
                        Math.toIntExact(gen.number("dimensions")),true,
                        regions.stream().map(row->new Region(row.text("city"),row.text("district"))).toList(),
                        source!=null);
            }));
        }finally{permits.leave();}
    }

    @PostMapping("/api/rent-assistant/vector-candidates")
    public ApiResponse<Candidates> candidates(@RequestBody Ask ask,Authentication auth){
        BusinessActor.from(auth).require("TENANT");
        if(ask.keyword()==null)return ApiResponse.success(search(ask));
        if(source==null)throw conflict("当前实例未启用联合召回");
        if(ask.keywordIds()==null || !ask.keywordIds().isEmpty())
            throw bad("不能同时指定关键词和候选编号");
        ask.keyword().validate();
        String vector=validated(ask);
        // The existing controller enforces tenant visibility, listing revision
        // and availability. Do not hold a JDBC connection during ES or RPC I/O.
        List<SearchController.Candidate> items=source.currentCandidates(
                new SearchController.Ask(ask.keyword().text(),null,ask.city(),ask.district(),
                        ask.rentalMode(),ask.minRentFen(),ask.maxRentFen(),ask.keyword().sort(),200),auth
        );
        var excluded=Set.copyOf(ask.exclude());
        var keywords=items.stream().filter(item->!excluded.contains(item.unitId())
                && (ask.target()==null || ask.target()==item.unitId())).toList();
        List<Long> ids=keywords.stream().map(SearchController.Candidate::unitId).toList();
        if(!ids(ids,200))throw ElasticIndex.unavailable();
        var bound=new Ask(ask.generation(),ask.model(),ask.template(),ask.vector(),ask.city(),ask.district(),
                ask.rentalMode(),ask.minRentFen(),ask.maxRentFen(),ask.target(),ask.exclude(),ids,ask.limit());
        var result=searchValidated(bound,vector);
        return ApiResponse.success(new Candidates(result.generation(),result.hits(),result.keys(),keywords));
    }

    Candidates search(Ask ask){
        if(ask.keyword()!=null)throw bad("联合检索必须从已鉴权入口执行");
        return searchValidated(ask,validated(ask));
    }

    private static String validated(Ask ask){
        if(ask.generation()<=0 || !VectorFormat.MODEL.equals(ask.model()) || !VectorFormat.TEMPLATE.equals(ask.template())
                || ask.limit()<1 || ask.limit()>80 || ask.target()!=null && ask.target()<=0
                || ask.minRentFen()!=null && ask.minRentFen()<0 || ask.maxRentFen()!=null && ask.maxRentFen()<1
                || ask.minRentFen()!=null && ask.maxRentFen()!=null && ask.maxRentFen()<ask.minRentFen()
                || ask.city()!=null && ask.city().length()>80 || ask.district()!=null && ask.district().length()>80
                || ask.rentalMode()!=null && !Set.of("","WHOLE","ROOM").contains(ask.rentalMode())
                || !ids(ask.exclude(),500) || !ids(ask.keywordIds(),200))throw bad("向量请求参数无效");
        return VectorFormat.literal(ask.vector());
    }

    private Candidates searchValidated(Ask ask,String vector){
        if(!permits.enter())throw ElasticIndex.unavailable();
        try {
            return read.execute(status->{
                var gen=generation();
                if(gen==null || gen.number("generation")!=ask.generation() || !ask.model().equals(gen.text("model"))
                        || !ask.template().equals(gen.text("template")))throw conflict("向量索引代已变更");
                db.one("""
                    SELECT set_config('statement_timeout','1600ms',true),
                           set_config('hnsw.iterative_scan','relaxed_order',true),
                           set_config('hnsw.max_scan_tuples',?,true),
                           set_config('hnsw.scan_mem_multiplier','1',true),
                           set_config('hnsw.ef_search',?,true)
                    """,Integer.toString(scanLimit),Integer.toString(ef));
                return query(ask,vector);
            });
        }finally{permits.leave();}
    }

    private static boolean ids(List<Long> values,int cap){
        return values!=null && values.size()<=cap && values.stream().allMatch(id->id!=null && id>0)
                && new HashSet<>(values).size()==values.size();
    }
    private static String slots(List<Long> values){return String.join(",",Collections.nCopies(values.size(),"?"));}

    /** The region count bounds this filtered search in the same snapshot as the final query. */
    boolean useExact(Ask ask){
        if("exact".equals(plan) || ask.target()!=null)return true;
        if(exactFilterCap==0 || ask.city()==null || ask.city().isBlank())return false;
        String city=SearchSources.city(ask.city());
        String count="SELECT COALESCE(SUM(units),0) FROM semantic.region WHERE generation=? AND city=?";
        long upper=ask.district()==null || ask.district().isBlank() ?
                db.count(count,ask.generation(),city) :
                db.count(count+" AND district=?",ask.generation(),city,ask.district());
        if(upper<=exactFilterCap)return true;
        if(ask.minRentFen()==null && ask.maxRentFen()==null && ask.exclude().isEmpty() &&
                (ask.rentalMode()==null || ask.rentalMode().isBlank()))return false;
        // A large city can still have a selective price or rental-mode filter. Stop at cap+1
        // and use exactly the same eligibility predicate and repeatable-read snapshot as the query.
        var sql=new StringBuilder("SELECT COUNT(*) FROM (SELECT 1 FROM semantic.unit_state s WHERE s.generation=?");
        var bind=new ArrayList<Object>();
        bind.add(ask.generation());
        eligibility(ask,sql,bind);
        sql.append(" LIMIT ?) eligible");
        bind.add(exactFilterCap+1);
        return db.count(sql.toString(),bind.toArray())<=exactFilterCap;
    }

    private static void eligibility(Ask ask,StringBuilder sql,List<Object> bind){
        sql.append(" AND NOT s.tombstone AND s.doc_key IS NOT NULL");
        if(ask.city()!=null && !ask.city().isBlank()){sql.append(" AND s.city=?");bind.add(SearchSources.city(ask.city()));}
        if(ask.district()!=null && !ask.district().isBlank()){sql.append(" AND s.district=?");bind.add(ask.district());}
        if(ask.rentalMode()!=null && !ask.rentalMode().isBlank()){sql.append(" AND s.mode=?");bind.add(ask.rentalMode());}
        if(ask.minRentFen()!=null){sql.append(" AND s.rent_fen>=?");bind.add(ask.minRentFen());}
        if(ask.maxRentFen()!=null){sql.append(" AND s.rent_fen<=?");bind.add(ask.maxRentFen());}
        if(ask.target()!=null){sql.append(" AND s.unit_id=?");bind.add(ask.target());}
        if(!ask.exclude().isEmpty()){sql.append(" AND s.unit_id NOT IN (").append(slots(ask.exclude())).append(')');bind.addAll(ask.exclude());}
    }

    private Candidates query(Ask ask,String vector){
        boolean exact=useExact(ask);
        boolean half=!exact && "half".equals(plan);
        String distance=half?"v.embedding::halfvec(1024) <=> CAST(? AS halfvec(1024))":
                "v.embedding <=> CAST(? AS vector(1024))";
        // Adding zero makes the exact reference path ineligible for an approximate ordered scan.
        if(exact)distance="("+distance+")+0";
        var sql=new StringBuilder("SELECT s.unit_id,s.revision,s.doc_key,v.embedding,"+distance+
                " AS distance FROM ");
        var bind=new ArrayList<Object>();
        bind.add(vector);
        if(exact){
            if("exact".equals(plan)){
                sql.append("semantic.unit_vector v JOIN semantic.unit_state s USING(generation,unit_id,content_key) "+
                        "WHERE v.generation=?");
            }else{
                // The candidate set is bounded. Probe its matching vector rather than scanning the whole graph.
                sql.append("""
                    semantic.unit_state s CROSS JOIN LATERAL (
                        SELECT v.embedding FROM semantic.unit_vector v
                        WHERE v.generation=s.generation AND v.unit_id=s.unit_id AND v.content_key=s.content_key LIMIT 1
                    ) v WHERE s.generation=?
                    """);
            }
            bind.add(ask.generation());
        }else{
            // The state PK permits one match per vector. Keep the lookup correlated so the planner can
            // walk the ordered HNSW index and apply every eligibility check before counting a hit.
            sql.append("""
                semantic.unit_vector v CROSS JOIN LATERAL (SELECT s.unit_id,s.revision,s.doc_key FROM semantic.unit_state s
                WHERE s.generation=v.generation AND s.unit_id=v.unit_id AND s.content_key=v.content_key
                """);
        }
        eligibility(ask,sql,bind);
        if(!exact){
            sql.append(" LIMIT 1) s WHERE v.generation=?");
            bind.add(ask.generation());
        }
        sql.append(exact?" ORDER BY distance,s.unit_id LIMIT ?":" ORDER BY distance LIMIT ?");
        // Relaxed HNSW scans may discover nearer items late. Take 25% extra and force a full
        // outer sort. Half-precision candidates are always rescored with the original vectors.
        bind.add(exact?ask.limit():ask.limit()+(ask.limit()+3)/4);
        String score=half?"embedding <=> CAST(? AS vector(1024))":exact?"distance":"distance+0";
        String outer="SELECT unit_id,revision,doc_key,"+score+" AS distance";
        if(half)bind.addFirst(vector);
        var rows=db.list(outer+" FROM ("+sql+") nearest ORDER BY distance,unit_id LIMIT "+ask.limit(),bind.toArray());
        var hits=new ArrayList<Hit>();
        var keys=new HashMap<Long,String>();
        for(var row:rows){
            long id=row.number("unit_id");
            double d=((Number)row.values().get("distance")).doubleValue();
            if(!Double.isFinite(d))throw ElasticIndex.unavailable();
            hits.add(new Hit(id,row.number("revision"),row.text("doc_key"),d));
            keys.put(id,row.text("doc_key"));
        }
        if(!ask.keywordIds().isEmpty()){
            var params=new ArrayList<Object>();
            params.add(ask.generation());params.addAll(ask.keywordIds());
            for(var row:db.list("SELECT unit_id,doc_key FROM semantic.unit_state WHERE generation=? AND NOT tombstone "+
                    "AND doc_key IS NOT NULL AND unit_id IN ("+slots(ask.keywordIds())+")",params.toArray()))
                keys.put(row.number("unit_id"),row.text("doc_key"));
        }
        return new Candidates(ask.generation(),hits,keys);
    }
}
