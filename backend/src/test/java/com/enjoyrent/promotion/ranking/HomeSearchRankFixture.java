package com.enjoyrent.promotion.ranking;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import static org.mockito.Mockito.*;

/** 固定推荐榜的候选 ID，其余资格、卡片、搜索与总数全部走真实数据库。 */
@TestConfiguration(proxyBeanMethods = false)
public class HomeSearchRankFixture {
    @Bean HomeFeed fixtureHomeFeed(HomeRankQuery sql) {
        var ranks = mock(HomeRankStore.class);
        var hot = new ArrayList<>(List.of(6L, 5L, 3L, 4L, 8L));
        for (long id = 13000; hot.size() < 60; id--) hot.add(id);
        when(ranks.page("", 0, 60)).thenReturn(new HomeRankStore.Slice("test", hot));
        return new HomeFeed(ranks, sql);
    }
}
