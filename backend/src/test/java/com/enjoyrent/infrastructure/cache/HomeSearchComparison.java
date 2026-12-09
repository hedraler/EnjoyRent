package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.promotion.mapper.HomePostSearchMapper;
import com.enjoyrent.promotion.ranking.HomeSearchTerms;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import static com.enjoyrent.infrastructure.cache.HomePostSearchHttpIT.*;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.Node;
import static org.assertj.core.api.Assertions.assertThat;

/** A paired HTTP benchmark. All variants share one immutable data set during each measurement. */
final class HomeSearchComparison {
    private HomeSearchComparison() {}
    private static final String[] MODES = {"literal","previous","optimized"};
    private static final int[][] ORDERS = {{0,1,2},{1,2,0},{2,0,1},{2,1,0},{1,0,2},{0,2,1}};
    private static final int WARM = Integer.getInteger("test.home.search.warmups", 2);
    private static final int ROUNDS = Integer.getInteger("test.home.search.rounds", 6);
    private record Sample(String dataset, int round, String query, int position, int mode, long ns, long total) {}

    static void run(Node literal, Node previous, Node optimized, JdbcTemplate db) throws Exception {
        var nodes = List.of(literal,previous,optimized);
        var dir = Path.of(System.getProperty("test.home.search.output","target/home-search-comparison"));
        Files.createDirectories(dir);
        assertThat(WARM).isPositive(); assertThat(ROUNDS).isPositive();
        var samples = new ArrayList<Sample>();
        var plans = new StringBuilder();
        var words = QUERIES.stream().filter(q -> !q.equals("!!!")).toList();
        for (var q : words) {
            assertThat(get(optimized,q,2,5,null)).as("second page %s",q).isEqualTo(get(previous,q,2,5,null));
        }
        for (var q : List.of("地铁通勤","WiFi 猫","猫","绝无匹配")) {
            for (int page : List.of(1,2,3,10000))
                assertThat(get(optimized,q,page,2,null)).as("page %s %s",page,q).isEqualTo(get(previous,q,page,2,null));
        }
        explain(previous,"地铁通勤",true,"find"); explain(previous,"地铁通勤",true,"count");
        explain(optimized,"地铁通勤",true,"pageIds"); explain(optimized,"地铁通勤",true,"exactCount");
        explain(optimized,"整租",true,"countedPage"); explain(optimized,"猫",true,"countedPage");
        explain(literal,"地铁通勤",false,"find");
        for (var q : List.of("地铁通勤","整租","猫")) {
            analyze(literal,"literal",q,"find",plans);
            analyze(previous,"previous",q,"find",plans); analyze(previous,"previous",q,"count",plans);
            analyze(optimized,"optimized",q,q.equals("地铁通勤")?"pageIds":"countedPage",plans);
        }
        measure("main",nodes,words,samples);
        concurrent(nodes,words,samples);
        // Stress the promotion eligibility path separately. Keep the initial 12,008-post comparison intact.
        db.update("""
                INSERT INTO community_post(author_user_id,title,body,photo_ids_json,status,cooperation_id,created_at)
                WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<900)
                SELECT 1,CONCAT('河景地铁',n),'通勤可短租，带猫入住','[]',
                       IF(MOD(n,10)=0,'HIDDEN','PUBLIC'),1+MOD(n,3),'2025-03-01' FROM seq
                """);
        assertThat(get(optimized,"河景",1,12,null).path("total").asInt()).isEqualTo(541);
        analyze(optimized,"optimized/promotion","河景","countedPage",plans);
        measure("promotion",nodes,List.of("河景","地铁通勤","猫","短租"),samples);
        Files.writeString(dir.resolve("plans.txt"),plans);
        var raw = new StringBuilder("dataset\tround\tquery\tposition\tmode\telapsed_ns\ttotal\n");
        for (var s : samples) raw.append(s.dataset).append('\t').append(s.round).append('\t').append(s.query)
                .append('\t').append(s.position).append('\t').append(MODES[s.mode]).append('\t').append(s.ns)
                .append('\t').append(s.total).append('\n');
        Files.writeString(dir.resolve("samples.tsv"),raw);
        var summary = new StringBuilder("dataset\tmode\tn\tmean_ms\tp95_ms\n");
        for (String dataset : List.of("main","main-c4","promotion")) for (int i=0; i<nodes.size(); i++) {
            final int mode=i;
            var times=samples.stream().filter(s->s.dataset.equals(dataset) && s.mode==mode)
                    .mapToLong(Sample::ns).sorted().toArray();
            var line=String.format(Locale.ROOT,"%s\t%s\t%d\t%.3f\t%.3f",dataset,MODES[i],times.length,
                    Arrays.stream(times).average().orElseThrow()/1e6,times[(int)Math.ceil(times.length*.95)-1]/1e6);
            summary.append(line).append('\n');
            System.out.println("HOME_COMPARE "+line);
        }
        Files.writeString(dir.resolve("summary.tsv"),summary);
    }

    private static void measure(String dataset,List<Node> nodes,List<String> words,List<Sample> samples) throws Exception {
        for (int r=-WARM; r<ROUNDS; r++) {
            var order = new ArrayList<>(words);
            Collections.shuffle(order,new Random(20261208L+r));
            for (String q : order) {
                JsonNode[] data=new JsonNode[3];
                int pos=0;
                for (int mode : ORDERS[Math.floorMod(r+words.indexOf(q),ORDERS.length)]) {
                    var node=nodes.get(mode);
                    String route=path(q,1,12);
                    long start=System.nanoTime();
                    var response=node.send(route,"GET",null,null);
                    long ns=System.nanoTime()-start;
                    data[mode]=node.data(response,200);
                    if(r>=0) samples.add(new Sample(dataset,r+1,q,pos+1,mode,ns,data[mode].path("total").asLong()));
                    pos++;
                }
                assertThat(data[2]).as("%s, round %d, query %s",dataset,r,q).isEqualTo(data[1]);
            }
            System.out.printf("HOME_COMPARE_ROUND dataset=%s round=%d/%d%n",dataset,r+1,ROUNDS);
        }
    }

    /** One mode at a time, four in-flight requests, identical query order for all three modes per round. */
    private static void concurrent(List<Node> nodes,List<String> words,List<Sample> samples) throws Exception {
        record Observation(String word,long ns,JsonNode body) {}
        try (var clients=Executors.newFixedThreadPool(4)) {
            for(int r=-WARM; r<ROUNDS; r++) {
                var order=new ArrayList<>(words);
                Collections.shuffle(order,new Random(303760L+r));
                var reference=new HashMap<String,JsonNode>();
                int position=0;
                for(int mode:ORDERS[Math.floorMod(r,ORDERS.length)]) {
                    position++;
                    var node=nodes.get(mode);
                    var requests=new ArrayList<Future<Observation>>();
                    for(String word:order) requests.add(clients.submit(()->{
                        String route=path(word,1,12);
                        long start=System.nanoTime();
                        var response=node.send(route,"GET",null,null);
                        long elapsed=System.nanoTime()-start;
                        return new Observation(word,elapsed,node.data(response,200));
                    }));
                    for(var request:requests) {
                        var obs=request.get();
                        if (mode!=0) {
                            var other=reference.putIfAbsent(obs.word,obs.body);
                            if(other!=null) assertThat(obs.body).as("concurrency=4, %s",obs.word).isEqualTo(other);
                        }
                        if(r>=0) samples.add(new Sample("main-c4",r+1,obs.word,position,mode,obs.ns,obs.body.path("total").asLong()));
                    }
                }
                System.out.printf("HOME_COMPARE_ROUND dataset=main-c4 round=%d/%d%n",r+1,ROUNDS);
            }
        }
    }

    private static void analyze(Node node,String mode,String query,String method,StringBuilder plans) throws Exception {
        var ctx=node.context.getApplicationContext();
        var cfg=ctx.getBean(SqlSessionFactory.class).getConfiguration();
        var ms=cfg.getMappedStatement(HomePostSearchMapper.class.getName()+"."+method);
        var args=Map.of("q",HomeSearchTerms.parse(query),"fulltext",!mode.equals("literal"),"size",method.equals("pageIds")?13:12,
                "offset",0,"asOf",ctx.getBean(HomePostSearchMapper.class).databaseTime());
        var bound=ms.getBoundSql(args);
        try (var c=node.sql.getConnection(); var ps=c.prepareStatement("EXPLAIN ANALYZE "+bound.getSql())) {
            cfg.newParameterHandler(ms,args,bound).setParameters(ps);
            try(var rs=ps.executeQuery()) {
                plans.append("\n[").append(mode).append(" / ").append(query).append(" / ").append(method).append("]\n");
                while(rs.next()) plans.append(rs.getString(1)).append('\n');
            }
        }
    }
}
