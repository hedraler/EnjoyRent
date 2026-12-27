package com.enjoyrent.search;

import com.enjoyrent.transport.Display.PostWindow;
import com.enjoyrent.transport.Display.VersionedPost;
import com.enjoyrent.transport.InternalClient;
import com.enjoyrent.transport.ServiceDirectory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * 在隔离的单节点 Elasticsearch 上验证万条推广帖查询、跨批游标和可见性分页。
 * 搜索适配器和排序计划使用真实实现，推广来源由可计数的替身返回合成数据。
 * 仅允许连接本轮新建的回环测试容器，测试结束后由启动器回收整个容器。
 */
@EnabledIfEnvironmentVariable(named = "ER_UX_ES_CLUSTER", matches = "er-ux-[a-f0-9]{32}")
class ElasticPostPaginationIT {
    private static final int COUNT = 10_000;
    private final ObjectMapper json = new ObjectMapper();
    private final InternalClient client = mock(InternalClient.class);
    private final List<Integer> windows = new ArrayList<>();
    private SearchController controller;

    /** 写入之前校验随机集群名、回环动态端口、镜像版本以及测试别名尚不存在。 */
    private ElasticIndex isolated(Path base) throws Exception {
        int port = Integer.parseInt(System.getenv("ER_UX_ES_PORT"));
        assertTrue(port > 1024 && port < 65536 && port != 29200 && port != 9200);
        String origin = "http://127.0.0.1:" + port;
        String password = System.getenv("ER_UX_ES_PASSWORD");
        assertTrue(password != null && password.matches("[0-9a-f]{64}"));
        String basic = Base64.getEncoder().encodeToString(("elastic:" + password).getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(URI.create(origin + "/"))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Basic " + basic).GET().build();
        try (var http = HttpClient.newHttpClient()) {
            var reply = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, reply.statusCode());
            var info = json.readTree(reply.body());
            assertEquals(System.getenv("ER_UX_ES_CLUSTER"), info.path("cluster_name").asString());
            assertEquals("9.6.0", info.path("version").path("number").asString());
        }
        var services = new ServiceDirectory("exercise", "search", base.toAbsolutePath());
        var index = new ElasticIndex(services, json, password, origin, "elastic", 0, "writer");
        assertNull(index.active("posts"));
        return index;
    }

    /** 刻意让多条记录的租金和发布时间相同，分页必须使用编号作为最终排序键。 */
    private Map<String, Object> document(long id) {
        return Map.of("id", id, "version", id % 13 == 0 ? 1L : 2L, "created", id / 5 + 1_700_000_000_000L,
                "visible", true, "picture", true, "promotion", true, "rent", rent(id),
                "title", "整租阳光两居", "body", "步行至地铁站约八分钟", "mode", "WHOLE");
    }

    /** 生成重复的租金档位。 */
    private long rent(long id) {
        return 200_000L + id % 17 * 100L;
    }

    /** 每次向推广来源发送的条数单独记录，模拟版本失效、下架和权限变化。 */
    private SearchSources.Window source(PostWindow request) {
        windows.add(request.candidates().size());
        var candidates = request.candidates().stream()
                .filter(item -> item.version() == 2 && item.id() % 7 != 0 && item.id() % 11 != 0)
                .map(VersionedPost::id).toList();
        var cards = candidates.stream().skip(request.skip()).limit(request.take())
                .<JsonNode>map(id -> json.createObjectNode().put("id", id)).toList();
        return new SearchSources.Window(candidates.size(), cards);
    }

    /** 不依赖搜索返回值，直接从原始测试编号计算指定页的正确序列与下一页标记。 */
    private void checkPage(String sort, int page, int size, boolean exact) {
        Comparator<Long> newest = Comparator.reverseOrder();
        Comparator<Long> byRent = Comparator.comparingLong(this::rent);
        Comparator<Long> order = switch (sort) {
            case "rentAsc" -> byRent.thenComparing(newest);
            case "rentDesc" -> byRent.reversed().thenComparing(newest);
            default -> newest;
        };
        var eligible = LongStream.rangeClosed(1, COUNT)
                .filter(id -> id % 7 != 0 && id % 11 != 0 && id % 13 != 0).boxed().sorted(order).toList();
        windows.clear();
        long started = System.nanoTime();
        var actual = sort.equals("relevance")
                ? controller.posts("阳光", page, size, exact).data()
                : controller.discovery("", "", "", "WHOLE", null, null, sort, page, size, exact).data();
        long elapsedMicros = (System.nanoTime() - started) / 1000;
        assertEquals(eligible.stream().skip((long) (page - 1) * size).limit(size).toList(),
                actual.items().stream().map(item -> item.get("id").asLong()).toList());
        assertEquals(exact ? null : (Boolean) (eligible.size() > page * size), actual.hasNext());
        if (exact || page * size >= eligible.size()) {
            assertEquals((long) eligible.size(), actual.total());
            assertEquals(List.of(4096, 4096, 1808), windows);
        } else if (page == 1) {
            assertEquals(List.of(64), windows);
            assertNull(actual.total());
        }
        System.out.printf("UX_ES_PAGE %s %d %d %b %d %d %d%n", sort, page, size, exact, windows.size(),
                windows.stream().mapToInt(Integer::intValue).sum(), elapsedMicros);
    }

    /** 复用同一批已刷新的索引、来源替身和计数器，便于在隔离实例中交替比较两版控制器。 */
    record Sample(SearchSources sources, ElasticIndex index, ObjectMapper json, List<Integer> windows) { }

    /** 写入独立代，刷新并验证数量。来源替身只记录本次测试请求的候选批次。 */
    Sample seed(Path temp) throws Exception {
        var index = isolated(temp);
        var generation = index.name("posts");
        index.ensure(generation);
        for (int start = 1; start <= COUNT; start += 500) {
            var docs = LongStream.range(start, start + 500).mapToObj(this::document).toList();
            assertEquals(docs.size(), index.bulk(generation, docs).size());
        }
        index.refresh(generation);
        assertEquals(COUNT, index.count(generation));
        index.activate("posts", generation);
        when(client.call(eq("promotion"), eq("/internal/search/window"), any(PostWindow.class),
                eq(SearchSources.Window.class))).thenAnswer(invocation -> source(invocation.getArgument(2)));
        return new Sample(new SearchSources(client, json), index, json, windows);
    }

    /** 复查精确总数、快速首页、相关性、深页和空页。 */
    @Test
    void verifiedPagesAcrossTenThousandDocuments(@TempDir Path temp) throws Exception {
        var sample = seed(temp);
        controller = new SearchController(sample.sources(), sample.index(), sample.json(), null);
        checkPage("latest", 1, 12, true);
        checkPage("latest", 1, 12, false);
        checkPage("relevance", 1, 12, false);
        checkPage("rentAsc", 84, 50, false);
        checkPage("rentDesc", 114, 50, false);
        checkPage("latest", 200, 50, false);
    }
}
