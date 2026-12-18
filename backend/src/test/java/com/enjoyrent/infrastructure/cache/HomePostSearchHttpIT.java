package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.promotion.mapper.HomePostSearchMapper;
import com.enjoyrent.identity.service.LoginSessionStore;
import com.enjoyrent.promotion.ranking.HomeSearchTerms;
import com.enjoyrent.promotion.ranking.HomeRankQuery;
import com.enjoyrent.promotion.ranking.HomeFeed;
import com.enjoyrent.promotion.ranking.HomeRankStore;
import com.enjoyrent.promotion.ranking.HomeSearchRankFixture;
import com.enjoyrent.wallet.WalletTestDatabase;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import static com.enjoyrent.infrastructure.cache.PropertyCacheHttpIT.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 真实服务器和 HTTP 端口。所有 DDL、写入与基准样本仅在随机测试库执行。 */
class HomePostSearchHttpIT {
    @TempDir Path keys;
    /** 启用全文检索与优化查询的直读节点，使用固定排序样本核对搜索结果和执行耗时。 */
    @org.springframework.context.annotation.Import(HomeSearchRankFixture.class)
    @TestPropertySource(properties={"phase1.group=home-search","app.business-cache.mode=DIRECT","app.home-search.fulltext-enabled=true","app.home-search.optimized-enabled=true"})
    static class Full extends SearchNode {}
    /** 保留全文检索并关闭查询优化，作为同一批样本的旧版全文查询对照。 */
    @org.springframework.context.annotation.Import(HomeSearchRankFixture.class)
    @TestPropertySource(properties={"phase1.group=home-before","app.business-cache.mode=DIRECT","app.home-search.fulltext-enabled=true","app.home-search.optimized-enabled=false"})
    static class Previous extends SearchNode {}
    /** 关闭全文检索的直读节点，用于核对迁移前可用的字面匹配及其性能。 */
    @TestPropertySource(properties={"phase1.group=home-legacy","app.business-cache.mode=DIRECT","app.home-search.fulltext-enabled=false"})
    static class Legacy extends SearchNode {}
    /** 搜索对照共用配置，隔离会话存储、登录限流与无关后台任务，保留真实 HTTP、账户读取和数据库查询。 */
    @TestPropertySource(properties={"app.coupons.worker-enabled=false","app.business-cache.invalidate-in-direct=false"})
    static abstract class SearchNode extends NodeConfig {
        @MockitoBean LoginSessionStore sessions;
        @MockitoBean com.enjoyrent.identity.service.LoginRateLimiter loginRateLimiter;
    }
    static final List<String> QUERIES = List.of("地铁通勤","地铁 通勤","地铁地铁 通勤","地铁","通勤","地铁 猫","猫","猫 狗",
            "河景","合租室友","阳台 采光","整租","短租","主卧","电梯","公寓","隔音","厨房","押一付三","转租",
            "西溪绿道","1234","Loft","A座","WiFi","绝无匹配","-地铁* +通勤","!!!");
    /** 从仓库或后端目录定位测试用 SQL 文件，读入脚本并去掉独立行注释。 */
    static String script(String name) throws Exception {
        var root=Files.isDirectory(Path.of("infra/sql")) ? Path.of("infra/sql") : Path.of("../infra/sql");
        return Files.readString(root.resolve(name)).replaceAll("(?m)^\\s*--.*$","");
    }
    /** 用当前随机库的单个连接按顺序执行测试 DDL，给全文索引构建预留网络等待时间。 */
    static void execute(String source) throws Exception {
        try(var c=database.source().getConnection(); var s=c.createStatement()) {
            c.setNetworkTimeout(Runnable::run,120_000);
            for (String sql:source.split(";")) if (!sql.isBlank()) s.execute(sql);
        }
    }
    /** 核对分步建库、整合建库及旧表升级得到相同的全文索引，在迁移后的样本上比较三种搜索方式。 */
    @Test void newInstallAndMigrationProduceTheSameSearchIndex() throws Exception {
        try(var fresh=new WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql","create_promotion_tables.sql")) {
            freshIndex(new JdbcTemplate(fresh.source()));
        }
        try(var consolidated=new WalletTestDatabase("enjoy_rent_schema.sql")) {
            freshIndex(new JdbcTemplate(consolidated.source()));
        }
        files=keys;
        var pair=KeyPairGenerator.getInstance("RSA").generateKeyPair();
        pem("private",pair.getPrivate().getEncoded()); pem("public",pair.getPublic().getEncoded());
        Files.write(keys.resolve("owner.key"),new byte[32]);
        try(var old=new WalletTestDatabase("create_file_object_table.sql","create_owner_catalog_tables.sql")) {
            database=old;
            // Reproduce an actual pre-FTS table, with no hidden FTS_DOC_ID from an earlier index.
            execute(script("create_promotion_tables.sql").replaceAll("(?im)^\\s*FULLTEXT KEY ft_home_post_text[^\\n]+",""));
            execute(script("enjoy_rent_schema.sql"));
            execute(script("migrate_phase3_posts.sql"));
            var db=new JdbcTemplate(old.source());
            assertThat(db.queryForObject("SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND index_name='ft_home_post_text'",Integer.class)).isZero();
            db.update("INSERT INTO app_user(id,username,password_hash) VALUES(1,'home_search_creator','fixture')");
            bulk(db);
            try(var legacy=new Node(Legacy.class)) {
                // Login throttling and session storage are test doubles. Signatures, account reads and SQL are real.
                var active=new HashMap<String,Long>();
                var sessions=legacy.context.getApplicationContext().getBean(LoginSessionStore.class);
                doAnswer(call -> {active.put(call.getArgument(0),call.getArgument(1));return null;})
                        .when(sessions).create(anyString(),anyLong(),anyString(),any());
                when(sessions.remaining(anyString())).thenReturn(java.time.Duration.ofMinutes(15));
                String viewer=fixture(legacy);
                fixtures(db);
                System.out.printf("HOME_ENV mysql=%s ngram=%d public=%d%n",
                        db.queryForObject("SELECT VERSION()", String.class), db.queryForObject("SELECT @@ngram_token_size",Integer.class),
                        db.queryForObject("SELECT COUNT(*) FROM community_post WHERE status='PUBLIC'",Long.class));
                assertThat(ids(get(legacy,"地铁通勤",1,12,null))).containsExactly(1L);
                migrate(db);
                index(db);
                try(var full=new Node(Full.class); var previous=new Node(Previous.class)) {
                    var sessionCheck=full.context.getApplicationContext().getBean(LoginSessionStore.class);
                    when(sessionCheck.active(anyString(),anyLong()))
                            .thenAnswer(call -> Objects.equals(active.get((String)call.getArgument(0)),call.getArgument(1)));
                    verify(full,legacy,viewer,db);
                    HomeSearchComparison.run(legacy,previous,full,db);
                }
            }
        } finally { database=null; }
    }
    /** 检查标题与正文的联合全文索引、ngram 解析器、分词长度和 MySQL 版本。 */
    static void index(JdbcTemplate db) {
        String ddl=db.queryForMap("SHOW CREATE TABLE community_post").get("Create Table").toString().toLowerCase(Locale.ROOT);
        assertThat(ddl).contains("fulltext key `ft_home_post_text` (`title`,`body`)","with parser `ngram`");
        assertThat(db.queryForObject("SELECT @@ngram_token_size",Integer.class)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT VERSION()",String.class)).startsWith("8.4.");
    }
    /** 在新库写入中英文混排的帖子，验证标题和正文都能通过全文索引检索。 */
    static void freshIndex(JdbcTemplate db) {
        index(db);
        db.update("INSERT INTO app_user(id,username,password_hash) VALUES(1,'index_probe','fixture')");
        db.update("INSERT INTO community_post(author_user_id,title,body,photo_ids_json) VALUES(1,'A座','提供WiFi','[]')");
        for (String term : List.of("A座", "WiFi"))
            assertThat(db.queryForObject("SELECT COUNT(*) FROM community_post WHERE MATCH(title,body) AGAINST(? IN BOOLEAN MODE)",
                    Long.class, HomeSearchTerms.parse(term).booleanQuery())).isOne();
    }
    /** 分批写入一万二千篇包含常见租房词、不同语言和可见状态的基准帖子。 */
    static void bulk(JdbcTemplate db) {
        for(int batch=0;batch<12;batch++) db.update("""
            INSERT INTO community_post(id,author_user_id,title,body,photo_ids_json,status,created_at)
            WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<1000)
            SELECT ?+n,1,CONCAT(ELT(1+MOD(n,8),'合租室友','采光阳台','整租公寓','短租主卧','电梯厨房','隔音转租','西溪绿道','普通日记'),n),
                   CONCAT(REPEAT('周末记录看房体验，窗外有树。',10),ELT(1+MOD(n,5),'押一付三','有狗','带猫','1234','Loft')),
                   '[]',IF(MOD(n,19)=0,'HIDDEN','PUBLIC'),'2025-01-01' FROM seq
            """,1000+batch*1000);
    }
    /** 补充普通帖、隐藏帖、不同授权期限的推广帖和个人浏览记录，构造能逐条核对的搜索边界。 */
    static void fixtures(JdbcTemplate db) {
        long owner=db.queryForObject("SELECT id FROM app_user WHERE username='phase1_owner'",Long.class);
        db.update("""
            INSERT INTO cooperation(id,unit_id,owner_user_id,creator_user_id,arrival_fen,deal_fen,rules_version,
              expires_at,status,request_id,accepted_at) VALUES
              (1,42,?,1,1,1,'v1',UTC_TIMESTAMP()+INTERVAL 30 DAY,'ACTIVE',UUID(),UTC_TIMESTAMP()),
              (2,20,?,1,1,1,'v1',UTC_TIMESTAMP()-INTERVAL 1 DAY,'ACTIVE',UUID(),UTC_TIMESTAMP()),
              (3,10,?,1,1,1,'v1',UTC_TIMESTAMP()+INTERVAL 30 DAY,'ACTIVE',UUID(),UTC_TIMESTAMP())
            """,owner,owner,owner);
        db.update("""
            INSERT INTO community_post(id,author_user_id,title,body,photo_ids_json,status,cooperation_id,created_at) VALUES
              (1,1,'地铁通勤日记','普通记录','[]','PUBLIC',NULL,'2025-02-01'),
              (2,1,'地铁周记','记录通勤','[]','PUBLIC',NULL,'2025-02-02'),
              (3,1,'地铁游记','沿途风景，地铁地铁地铁','[]','PUBLIC',NULL,'2025-02-03'),
              (4,1,'河景地铁','带猫入住，临水看房','[]','PUBLIC',1,'2025-02-03'),
              (5,1,'河景地铁通勤','已到期','[]','PUBLIC',2,'2025-02-05'),
              (6,1,'河景地铁通勤','已隐藏','[]','HIDDEN',NULL,'2025-02-06'),
              (7,1,'稀有巷口','旧帖，A座提供WiFi','[]','PUBLIC',NULL,'2020-01-01'),
              (8,1,'临水看房','公园附近，wi if fi，带猫','[]','PUBLIC',3,'2025-02-04')
            """);
        db.update("INSERT INTO user_post_view(user_id,post_id) VALUES(?,4)",owner);
        db.update("INSERT INTO user_property_view(user_id,property_id) VALUES(?,42)",owner);
    }
    /** 并行执行索引迁移与单行更新，观察测试库内的元数据锁等待并记录两项操作的耗时。 */
    static void migrate(JdbcTemplate db) throws Exception {
        String migration=script("migrate_home_post_search.sql");
        // 仅查看测试账号在当前随机库的连接，不为观察 DDL 授予跨库 PROCESS 或 performance_schema 权限。
        try(var pool=Executors.newFixedThreadPool(2)) {
            long start=System.nanoTime();
            var ddl=pool.submit(()->{execute(migration); return System.nanoTime();});
            boolean alterVisible=false;
            while(!ddl.isDone() && !alterVisible) {
                alterVisible=db.queryForObject("""
                    SELECT COUNT(*)>0 FROM information_schema.processlist
                    WHERE db=DATABASE() AND id<>CONNECTION_ID() AND info LIKE 'ALTER TABLE community_post%'
                    """,Boolean.class);
                if(!alterVisible) Thread.sleep(5);
            }
            var write=pool.submit(()->{
                try(var c=database.source().getConnection(); var probe=c.createStatement()) {
                    c.setNetworkTimeout(Runnable::run,120_000);
                    long before=System.nanoTime();
                    assertThat(probe.executeUpdate("UPDATE community_post SET version=version+1 WHERE id=1")).isOne();
                    return System.nanoTime()-before;
                }
            });
            boolean blocked=false;
            while(!write.isDone() && !blocked) {
                blocked=db.queryForObject("""
                    SELECT COUNT(*)>0 FROM information_schema.processlist
                    WHERE db=DATABASE() AND id<>CONNECTION_ID() AND info LIKE 'UPDATE community_post SET version=%'
                      AND state='Waiting for table metadata lock'
                    """,Boolean.class);
                if(!blocked) Thread.sleep(5);
            }
            System.out.printf(Locale.ROOT,"HOME_DDL rows=%d ddlMs=%.1f sawAlter=%s sawWriteLock=%s writeMs=%.1f%n",
                    db.queryForObject("SELECT COUNT(*) FROM community_post",Integer.class),
                    (ddl.get()-start)/1e6,alterVisible,blocked,write.get()/1e6);
        }
    }
    /** 按 UTF-8 编码关键词并拼接首页搜索的页码与页大小参数。 */
    static String path(String q,int page,int size) {
        return "/api/posts?q="+URLEncoder.encode(q,StandardCharsets.UTF_8)+"&page="+page+"&size="+size;
    }
    /** 以指定访问者身份请求某一页搜索结果，要求成功响应后返回业务数据。 */
    static JsonNode get(Node node,String q,int page,int size,String token) throws Exception {
        return node.data(node.send(path(q,page,size),"GET",null,token),200);
    }
    /** 按返回顺序提取帖子编号，用于比较排序和跨页结果。 */
    static List<Long> ids(JsonNode data) {
        var values=new ArrayList<Long>(); data.path("items").forEach(p->values.add(p.path("id").asLong())); return values;
    }
    /** 核对多词检索、单字匹配、分页和个人阅读标记，并逐项改变推广授权、上架状态、账号及租赁条件，检查可见性。 */
    static void verify(Node full,Node legacy,String viewer,JdbcTemplate db) throws Exception {
        for (String q:List.of("地铁通勤","地铁 通勤","地铁 地铁 通勤","+地铁* -通勤")) {
            var first=get(full,q,1,2,null); var second=get(full,q,2,2,null);
            assertThat(ids(first)).containsExactly(1L,2L); assertThat(ids(second)).containsExactly(4L,3L);
            assertThat(first.path("total").asInt()).isEqualTo(4); assertThat(second.path("total").asInt()).isEqualTo(4);
        }
        assertThat(ids(get(full,"地铁 猫",1,12,null))).containsExactly(4L,3L,2L,1L);
        assertThat(get(full,"猫",1,12,null).path("total").asInt()).isGreaterThan(60);
        assertThat(get(full,"猫 狗",1,12,null).path("total").asInt()).isGreaterThan(get(full,"猫",1,12,null).path("total").asInt());
        assertThat(ids(get(full,"猫",8,12,null))).hasSize(12);
        assertThat(ids(get(full,"稀有巷口",1,12,null))).containsExactly(7L);
        for (String q : List.of("A座","WiFi","WiFi 猫")) {
            var matches = get(full,q,1,12,null);
            assertThat(ids(matches)).containsExactly(7L);
            assertThat(matches.path("total").asInt()).isOne();
        }
        for(var node:List.of(legacy,full))
            assertThat(ids(get(node,"临水看房",1,12,null))).containsExactly(8L,4L);
        var ranked=get(full,"",1,12,null);
        var unranked=get(legacy,"",1,12,null);
        assertThat(ids(ranked)).startsWith(3L,4L,8L).doesNotContain(5L,6L,7L);
        assertThat(ids(unranked)).startsWith(13000L,12999L,12998L);
        long total=ranked.path("total").asLong();
        assertThat(total).isEqualTo(unranked.path("total").asLong())
                .isEqualTo(db.queryForObject("SELECT COUNT(*) FROM community_post WHERE status='PUBLIC' AND id<>5",Long.class));
        int last=(int)((total+49)/50);
        assertThat(ids(get(legacy,"",last,50,null))).endsWith(8L,7L,4L,3L,2L,1L);
        var viewed=get(full,"河景",1,12,viewer).path("items").get(0);
        assertThat(viewed.path("postViewed").asBoolean() && viewed.path("propertyViewed").asBoolean()).isTrue();
        assertThat(viewed.path("monthlyRentFen").asLong()).isEqualTo(180000);
        assertThat(get(full,"河景",1,12,null).path("items").get(0).path("postViewed").asBoolean()).isFalse();
        for(var node:List.of(legacy,full)) {
            assertThat(ids(get(node,"河景",1,12,null))).containsExactly(4L);
            assertThat(node.send(path("！！！",1,12),"GET",null,null).statusCode()).isEqualTo(400);
            assertThat(node.send(path("长".repeat(101),1,12),"GET",null,null).statusCode()).isEqualTo(400);
            assertThat(node.data(node.send("/api/posts","GET",null,null),200).path("size").asInt()).isEqualTo(12);
        }
        var rank=full.context.getApplicationContext().getBean(HomeRankQuery.class);
        var asOf=full.context.getApplicationContext().getBean(HomePostSearchMapper.class).databaseTime();
        var fallback=new HomeFeed(mock(HomeRankStore.class),rank).browse(1,12,null,asOf);
        assertThat(fallback.items()).extracting(p->p.id()).startsWith(8L,4L,3L,2L,1L);
        assertThat(fallback.total()).isEqualTo(total);
        assertThat(rank.score(4).eligible()).isTrue();
        assertThat(rank.score(5).eligible() || rank.score(6).eligible()).isFalse();
        for(var change:List.of(
                List.of("UPDATE cooperation SET status='REVOKED' WHERE id=1","UPDATE cooperation SET status='ACTIVE' WHERE id=1"),
                List.of("UPDATE rental_property SET published=FALSE WHERE id=42","UPDATE rental_property SET published=TRUE WHERE id=42"),
                List.of("UPDATE rental_property SET revision_number=2 WHERE id=42","UPDATE rental_property SET revision_number=1 WHERE id=42"),
                List.of("UPDATE app_user SET enabled=FALSE WHERE id=1","UPDATE app_user SET enabled=TRUE WHERE id=1"),
                List.of("INSERT INTO owner_profile(user_id,verified_owner_id) VALUES(1,1)","DELETE FROM owner_profile WHERE user_id=1"),
                List.of("UPDATE community_post SET author_user_id=(SELECT owner_user_id FROM cooperation WHERE id=1) WHERE id=4","UPDATE community_post SET author_user_id=1 WHERE id=4"))) {
            db.update(change.getFirst());
            for(var node:List.of(legacy,full)) {
                assertThat(get(node,"河景",1,12,null).path("total").asInt()).isZero();
                var blank=get(node,"",1,12,null);
                assertThat(ids(blank)).doesNotContain(4L,5L,6L);
                assertThat(blank.path("total").asLong()).isLessThan(total);
            }
            assertThat(rank.score(4).eligible()).isFalse();
            db.update(change.getLast());
        }
        db.update("""
                INSERT INTO booking(id,unit_id,property_id,tenant_user_id,owner_user_id,verified_owner_id,request_id,starts_at,property_snapshot_json)
                SELECT 1,42,42,1,owner_user_id,1,UUID(),UTC_TIMESTAMP(),'{}' FROM cooperation WHERE id=1
                """);
        db.update("""
                INSERT INTO lease_intent(booking_id,unit_id,tenant_user_id,owner_user_id,status,deadline,owner_evidence_json,tenant_evidence_json)
                SELECT 1,42,1,owner_user_id,'ACTIVE',UTC_TIMESTAMP(),'[]','[]' FROM cooperation WHERE id=1
                """);
        for(var node:List.of(legacy,full)) assertThat(get(node,"河景",1,12,null).path("total").asInt()).isZero();
        assertThat(rank.score(4).eligible()).isFalse();
        for (String state : List.of("DRAFT","REVIEW","DISPUTED","ENDED")) {
            db.update("UPDATE lease_intent SET status=? WHERE booking_id=1",state);
            assertThat(ids(get(full,"河景",1,12,null))).containsExactly(4L);
        }
    }
    /** 取出 MyBatis 实际生成并绑定参数的搜索 SQL，检查执行计划中帖子表使用的索引，单字查询单独处理。 */
    static void explain(Node node, String raw, boolean fulltext, String method) throws Exception {
        var cfg=node.context.getApplicationContext().getBean(SqlSessionFactory.class).getConfiguration();
        var ms=cfg.getMappedStatement(HomePostSearchMapper.class.getName()+"."+method);
        var args=Map.of("q",HomeSearchTerms.parse(raw),"fulltext",fulltext,"size",12,"offset",0,
                "asOf",node.context.getApplicationContext().getBean(HomePostSearchMapper.class).databaseTime());
        var bound=ms.getBoundSql(args);
        try(var c=database.source().getConnection(); var ps=c.prepareStatement("EXPLAIN "+bound.getSql())) {
            cfg.newParameterHandler(ms,args,bound).setParameters(ps);
            try(var rs=ps.executeQuery()) {
                boolean found=false;
                while(rs.next()) if ("p".equals(rs.getString("table"))) {
                    System.out.printf("HOME_PLAN query=%s fulltext=%s method=%s type=%s key=%s rows=%s%n",
                            raw,fulltext,method,rs.getString("type"),rs.getString("key"),rs.getString("rows"));
                    if(fulltext && !raw.equals("猫")) assertThat(rs.getString("key")).isEqualTo("ft_home_post_text");
                    found=true;
                }
                assertThat(found).isTrue();
            }
        }
    }
}
