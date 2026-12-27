package com.enjoyrent.search;

import com.enjoyrent.common.api.*;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.search.QueryPlan.*;
import com.enjoyrent.transport.*;
import com.enjoyrent.transport.Inventory.Listing;
import java.util.*;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.*;
import tools.jackson.databind.node.ObjectNode;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 组合索引候选和权威来源的实时校验结果。公开检索、助手候选及索引运维各自遵守原有授权边界。 */
@RestController
@RequiredArgsConstructor
public class SearchController implements AssistantCandidates {
    private final SearchSources source;
    private final ElasticIndex elastic;
    private final ObjectMapper json;
    private final org.springframework.beans.factory.ObjectProvider<IndexCatalog> catalogs;
    /** 只有持写许可的实例才可重建和切换索引。 */
    private IndexCatalog writer() {
        var writer=catalogs.getIfAvailable();
        if(writer==null)throw ElasticIndex.unavailable();
        return writer;
    }
    private static final int BATCH=200;

    /** 重建管理员指定的有效索引。 */
    @PostMapping("/api/admin/search/{kind}/rebuild")
    public ApiResponse<String> rebuild(@PathVariable String kind,Authentication auth){
        BusinessActor.from(auth).require("ADMIN");
        if(!Set.of("posts","units").contains(kind))throw missing();
        return ApiResponse.success(writer().rebuild(kind));
    }

    /** 按管理员请求切回已重新核验的备用代。 */
    @PostMapping("/api/admin/search/{kind}/rollback")
    public ApiResponse<String> rollback(@PathVariable String kind,Authentication auth){
        BusinessActor.from(auth).require("ADMIN");
        if(!Set.of("posts","units").contains(kind))throw missing();
        return ApiResponse.success(writer().rollback(kind));
    }

    /** 旧调用始终有精确总数。快速查询只在耗尽命中时返回总数，另提供经核验的下一页标记。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PostPage(List<JsonNode> items, int page, int size, Long total, Boolean hasNext) {}

    /** 搜索非空社区关键词，保持相关性和稳定编号排序。 */
    @GetMapping("/api/posts")
    public ApiResponse<PostPage> posts(@RequestParam String q,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size,
            @RequestParam(defaultValue="true") boolean exactTotal){
        return postPage(QueryPlan.words(q),Order.relevance,page,size,exactTotal);
    }

    /** 按地区、租金和排序查询当前可展示的推广帖。 */
    @GetMapping("/api/discovery/posts")
    public ApiResponse<PostPage> discovery(@RequestParam(defaultValue="") String province,
            @RequestParam(defaultValue="") String city,@RequestParam(defaultValue="") String district,
            @RequestParam(defaultValue="") String rentalMode,@RequestParam(required=false) Long minRentFen,
            @RequestParam(required=false) Long maxRentFen,@RequestParam(defaultValue="latest") String sort,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size,
            @RequestParam(defaultValue="true") boolean exactTotal){
        var criteria=new Criteria(province,city,district,rentalMode,minRentFen,maxRentFen,sort);
        return postPage(QueryPlan.discovery(criteria),Order.valueOf(sort),page,size,exactTotal);
    }

    /** 快速分页先取较小候选批次，只有来源确认多出一条可见记录才允许提前停止。 */
    private ApiResponse<PostPage> postPage(Object query,Order sort,int page,int size,boolean exactTotal){
        var result=new Page<JsonNode>(page,size);
        int limit = result.offset + size;
        int firstBatch = exactTotal ? Display.PostWindow.MAX_CANDIDATES
                : Math.clamp(2 * (limit + 1), 64, Display.PostWindow.MAX_CANDIDATES);
        boolean exhausted = scan("posts",query,sort,firstBatch,hits->{
            var candidates=hits.stream().map(h->new Display.VersionedPost(h.id(),h.version())).toList();
            var window=source.window(new Display.PostWindow(candidates,
                    Math.max(0,result.offset-result.total),result.size-result.items.size()));
            result.total=Math.addExact(result.total,window.total());
            result.items.addAll(window.cards());
            return exactTotal || result.total <= limit;
        });
        return ApiResponse.success(new PostPage(result.items, page, size,
                exhausted ? (long) result.total : null, exactTotal ? null : result.total > limit));
    }

    /** 按公开版本合并同房源的多个出租单元，返回精确分页。 */
    @GetMapping("/api/properties")
    public ApiResponse<PageResult<ObjectNode>> homes(@RequestParam(defaultValue="") String city,
            @RequestParam(defaultValue="") String rentalMode,@RequestParam(defaultValue="") String q,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="12") int size){
        var result=new Page<ObjectNode>(page,size);
        var seen=new HashSet<Long>();
        var criteria=new Criteria("",city,"",rentalMode,null,null,"latest");
        scan("units",QueryPlan.candidates(criteria,q,false),Order.latest,BATCH,hits->{
            var listings=current(hits);
            for(var hit:hits){
                Listing row=listings.get(hit.home());
                if(!valid(row,hit) || !seen.add(row.id()))continue;
                var snapshot=json.readTree(row.snapshot());
                var view=(ObjectNode)snapshot.path("input");
                view.put("id",row.id()).put("version",row.version()).put("status","APPROVED")
                        .put("revisionNumber",row.revision()).put("published",true).putPOJO("updatedAt",row.updated());
                view.set("units",snapshot.path("units"));
                view.putArray("history");
                result.add(view);
            }
            return true;
        });
        return ApiResponse.success(result.page());
    }

    /** 助手提供的检索词、位置、预算和候选上限。 */
    public record Ask(String text,String province,String city,String district,String rentalMode,
                      Long minRentFen,Long maxRentFen,String sort,int limit){}
    /** 传给助手复核的出租单元版本与排序信息。 */
    public record Candidate(long unitId,long propertyId,long version,double score,long monthlyRentFen){}
    /** 将可选文本转成去除首尾空白的查询值。 */
    private String value(String s){return s==null?"":s.trim();}

    /** 按委托权限读取未出租且版本匹配的候选，达到上限即停止。 */
    @PostMapping("/api/rent-assistant/candidates")
    public ApiResponse<List<Candidate>> candidates(@RequestBody Ask ask,Authentication auth){
        return ApiResponse.success(currentCandidates(ask,auth));
    }

    @Override public List<Candidate> currentCandidates(Ask ask,Authentication auth){
        BusinessActor.from(auth).require("TENANT");
        if(ask.limit()<1 || ask.limit()>200)throw bad("候选数量不正确");
        var criteria=new Criteria(value(ask.province()),value(ask.city()),value(ask.district()),value(ask.rentalMode()),
                ask.minRentFen(),ask.maxRentFen(),ask.sort()==null?"relevance":ask.sort());
        var rows=new ArrayList<Candidate>();
        scan("units",QueryPlan.candidates(criteria,ask.text(),true),Order.valueOf(criteria.sort()),BATCH,hits->{
            var listings=current(hits);
            for(var hit:hits){
                Listing row=listings.get(hit.home());
                if(!valid(row,hit) || row.occupied().contains(hit.id()))continue;
                for(JsonNode u:json.readTree(row.snapshot()).path("units")){
                    if(u.get("id").asLong()!=hit.id())continue;
                    rows.add(new Candidate(hit.id(),hit.home(),hit.version(),hit.score(),u.get("monthlyRentFen").asLong()));
                    if(rows.size()>=ask.limit())return false;
                }
            }
            return true;
        });
        return rows;
    }

    /** 批量取得索引候选对应的权威房源快照。 */
    private Map<Long,Listing> current(List<Hit> hits){
        var listings=new HashMap<Long,Listing>();
        for(var row:source.listings(hits.stream().map(Hit::home).distinct().toList()))listings.put(row.id(),row);
        return listings;
    }
    /** 检查房源是否仍可见且版本未变。 */
    private boolean valid(Listing listing,Hit hit){
        return listing!=null && listing.visible() && listing.version()==hit.version();
    }

    /** 排序命中的最小引用，不包含原始正文。 */
    private record Hit(long id,long version,long home,double score){}

    /** 按稳定排序逐批去重并复核。返回 true 表示已读完全部命中，提前停在满批时总数未知。 */
    private boolean scan(String kind,Object query,Order order,int size,Predicate<List<Hit>> consume){
        var plan=json.createObjectNode();
        boolean posts=kind.equals("posts");
        plan.put("track_total_hits",false);
        // Keep keyword evidence when the Agent asks for a price-first order.
        if(kind.equals("units"))plan.put("track_scores",true);
        plan.set("query",json.valueToTree(query));
        plan.set("sort",json.valueToTree(order.sort()));
        // Numeric doc values avoid decompressing each full article just to check the page total.
        plan.put("_source",false);
        var fields=plan.putArray("docvalue_fields").add("id").add("version");
        if(!posts)fields.add("home");
        var seen=new HashSet<Long>();
        while(true){
            plan.put("size",size);
            var hits=elastic.find(kind,plan);
            if(!hits.isArray())throw ElasticIndex.unavailable();
            List<Hit> rows=new ArrayList<>();
            JsonNode cursor=null;
            for(JsonNode entry:hits){
                var doc=entry.path("fields");
                long id=doc.path("id").path(0).asLong();
                long version=doc.path("version").path(0).asLong(-1);
                long home=posts?0:doc.path("home").path(0).asLong();
                if(id<=0 || version<0 || !posts && home<=0)throw ElasticIndex.unavailable();
                if(seen.add(id))rows.add(new Hit(id,version,home,
                        entry.path("_score").asDouble(0)));
                cursor=entry.get("sort");
            }
            boolean more = rows.isEmpty() || consume.test(rows);
            if(hits.size()<size)return true;
            if(!more)return false;
            // 候选稀疏时逐批扩大，避免对长段已下架记录不断发起小请求。
            if(posts)size = Math.min(size * 2, Display.PostWindow.MAX_CANDIDATES);
            if(cursor==null || cursor.equals(plan.get("search_after")))throw ElasticIndex.unavailable();
            plan.set("search_after",cursor);
        }
    }
    /** 保留请求页所需条目与已核实的数量，避免缓存其他页的卡片。 */
    private static final class Page<T>{
        final List<T> items=new ArrayList<>();
        final int page,size,offset;
        int total;
        /** 校验页码与页长后计算偏移。 */
        Page(int page,int size){PageResult.validate(page,size);this.page=page;this.size=size;this.offset=(page-1)*size;}
        /** 顺序计数，仅收集落入本页的记录。 */
        void add(T item){if(total++>=offset && items.size()<size)items.add(item);}
        /** 返回已经完成全量核验的精确页。 */
        PageResult<T> page(){return new PageResult<>(items,page,size,total);}
    }
}
