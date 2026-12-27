package com.enjoyrent.search;

import com.enjoyrent.transport.Display.PostWindow;
import com.enjoyrent.transport.Display.VersionedPost;
import com.enjoyrent.transport.InternalClient;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 验证公开帖子分页的扫描开销、排序和资格边界。
 * 运行真实 MVC、搜索计划、去重及来源响应核验，用可计数的替身模拟索引与推广服务。
 */
class PostPaginationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ElasticIndex index = mock(ElasticIndex.class);
    private final InternalClient client = mock(InternalClient.class);
    private final List<Integer> batches = new ArrayList<>();
    private final HashSet<Long> checked = new HashSet<>();
    private MockMvc mvc;
    private int hits = 10_000;
    private int firstEligible = 1;

    /** 让每第 31 个位置重复上一条，模拟同一公开编号出现在不同批次。 */
    private long id(int position) {
        return position % 31 == 0 ? position - 1L : position;
    }

    /** 每第 7 条已下架，每第 11 条失去展示资格，每第 13 条索引版本落后。 */
    private boolean visible(long id) {
        return id >= firstEligible && id % 7 != 0 && id % 11 != 0 && id % 13 != 0;
    }

    /** 逐批按 search_after 返回排序好的数值字段，并检查所有候选均经来源核验。 */
    @BeforeEach
    void configure() {
        var source = new SearchSources(client, json);
        mvc = MockMvcBuilders.standaloneSetup(new SearchController(source, index, json, null)).build();
        when(index.find(eq("posts"), any())).thenAnswer(call -> {
            ObjectNode plan = call.getArgument(1);
            assertFalse(plan.path("_source").asBoolean(true));
            assertFalse(plan.path("track_total_hits").asBoolean(true));
            assertEquals("desc", plan.path("sort").get(plan.path("sort").size() - 1).path("id").asString());
            int start = plan.path("search_after").path(0).asInt(0);
            int end = Math.min(hits, start + plan.path("size").asInt());
            batches.add(end - start);
            var rows = json.createArrayNode();
            for (int i = start + 1; i <= end; i++) {
                var row = rows.addObject();
                row.putArray("sort").add(i);
                var fields = row.putObject("fields");
                fields.putArray("id").add(id(i));
                fields.putArray("version").add(id(i) % 13 == 0 ? 1 : 2);
            }
            return rows;
        });
        when(client.call(eq("promotion"), eq("/internal/search/window"), any(PostWindow.class),
                eq(SearchSources.Window.class))).thenAnswer(call -> {
            PostWindow request = call.getArgument(2);
            for (VersionedPost post : request.candidates()) {
                assertTrue(checked.add(post.id()), "候选必须先按编号去重");
            }
            var ids = request.candidates().stream()
                    .filter(post -> post.version() == 2 && post.id() >= firstEligible
                            && post.id() % 7 != 0 && post.id() % 11 != 0)
                    .map(VersionedPost::id).toList();
            var cards = ids.stream().skip(request.skip()).limit(request.take())
                    .<JsonNode>map(id -> json.createObjectNode().put("id", id)).toList();
            return new SearchSources.Window(ids.size(), cards);
        });
    }

    /** 逐个位置生成独立的期望序列，验证空页、翻页和上一批末尾被过滤的情况。 */
    private JsonNode read(String url, int page, int size) throws Exception {
        batches.clear();
        checked.clear();
        var result = mvc.perform(get(url).param("page", String.valueOf(page)).param("size", String.valueOf(size)))
                .andExpect(status().isOk()).andReturn();
        var data = json.readTree(result.getResponse().getContentAsByteArray()).path("data");
        var eligible = IntStream.rangeClosed(1, hits).mapToLong(this::id).distinct()
                .filter(this::visible).boxed().toList();
        assertEquals(page, data.path("page").asInt());
        assertEquals(size, data.path("size").asInt());
        assertEquals(eligible.stream().skip((long) (page - 1) * size).limit(size).toList(),
                data.path("items").valueStream().map(item -> item.path("id").asLong()).toList());
        if (data.has("total")) {
            assertEquals(eligible.size(), data.get("total").asInt());
        }
        if (url.contains("exactTotal=false")) {
            assertTrue(data.path("hasNext").isBoolean());
            assertEquals(eligible.size() > page * size, data.path("hasNext").asBoolean());
        }
        return data;
    }

    /** 快速首页不因精确统计扫完万条，未指定新参数的旧调用仍有原样总数。 */
    @Test
    void firstPageAndExactCompatibility() throws Exception {
        var exact = read("/api/discovery/posts", 1, 12);
        assertEquals(List.of(4096, 4096, 1808), batches);
        assertEquals(9678, checked.size());
        assertEquals(4, exact.size());
        assertTrue(exact.has("total"));
        var quick = read("/api/discovery/posts?exactTotal=false", 1, 12);
        assertEquals(List.of(64), batches);
        assertEquals(62, checked.size());
        assertFalse(quick.has("total"));
        read("/api/discovery/posts?exactTotal=false&sort=rentAsc", 2, 12);
        read("/api/discovery/posts?exactTotal=false&sort=rentDesc", 4, 50);
        read("/api/posts?q=家&exactTotal=false", 1, 12);
        assertEquals(List.of(64), batches);
        assertTrue(read("/api/posts?q=家", 1, 12).has("total"));
    }

    /** 整批不可用时继续扫描，最大页长也不向下游请求第 51 张卡。 */
    @Test
    void skipUnavailableWindowsAndStopAtVerifiedNext() throws Exception {
        firstEligible = 350;
        assertFalse(read("/api/discovery/posts?exactTotal=false", 1, 50).has("total"));
        assertTrue(batches.size() > 1);
        assertTrue(checked.size() < 1000);
        firstEligible = 9950;
        assertTrue(read("/api/discovery/posts?exactTotal=false", 1, 50).has("total"));
        assertEquals(9678, checked.size());
        assertTrue(read("/api/discovery/posts?exactTotal=false", 3, 50).has("total"));
    }

    /** 不把索引的最后一条失效记录误当下一页，耗尽的结果同时提供精确总数。 */
    @Test
    void smallResultsAndInvalidLastCandidate() throws Exception {
        hits = 7;
        assertEquals(6, read("/api/discovery/posts?exactTotal=false", 1, 6).get("total").asInt());
        assertTrue(read("/api/discovery/posts?exactTotal=false", 1, 2).get("hasNext").asBoolean());
        hits = 0;
        assertEquals(0, read("/api/discovery/posts?exactTotal=false", 1, 12).get("total").asInt());
        hits = 64;
        firstEligible = 64;
        assertEquals(1, read("/api/discovery/posts?exactTotal=false", 1, 1).get("total").asInt());
        assertEquals(List.of(64, 0), batches);
    }
}
