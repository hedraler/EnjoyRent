package com.enjoyrent.promotion.service;

import com.enjoyrent.promotion.mapper.HomePostSearchMapper;
import com.enjoyrent.promotion.ranking.HomeRankQuery;
import com.enjoyrent.promotion.ranking.HomeSearchTerms;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.LocalDateTime;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class HomeSearchPagingTest {
    final HomePostSearchMapper mapper=mock(HomePostSearchMapper.class);
    final HomeRankQuery cards=mock(HomeRankQuery.class);
    final DiscoveryService service=new DiscoveryService(null,null,null,mapper,cards);
    final LocalDateTime asOf=LocalDateTime.of(2026,12,8,0,0);
    @BeforeEach void enableSearch() {
        ReflectionTestUtils.setField(service,"fulltextEnabled",true);
        ReflectionTestUtils.setField(service,"optimizedSearch",true);
        when(mapper.databaseTime()).thenReturn(asOf);
    }
    @Test void exactLastPageAndEmptyFirstPageCanSkipTheCount() {
        var q=HomeSearchTerms.parse("地铁 通勤");
        when(mapper.pageIds(q,asOf,3,2)).thenReturn(List.of(4L,3L));
        assertThat(service.home("地铁 通勤",2,2,null).total()).isEqualTo(4);
        when(mapper.pageIds(q,asOf,3,0)).thenReturn(List.of());
        assertThat(service.home("地铁 通勤",1,2,null).total()).isZero();
        verify(mapper,never()).exactCount(any(),any());
    }
    @Test void moreRowsAndOutOfRangePagesStillGetExactTotals() {
        var q=HomeSearchTerms.parse("地铁 通勤");
        when(mapper.pageIds(q,asOf,3,0)).thenReturn(List.of(1L,2L,4L));
        when(mapper.pageIds(q,asOf,3,4)).thenReturn(List.of());
        when(mapper.exactCount(q,asOf)).thenReturn(4L);
        assertThat(service.home("地铁 通勤",1,2,null).total()).isEqualTo(4);
        verify(cards).cards(List.of(1L,2L),0,asOf);
        assertThat(service.home("地铁 通勤",3,2,null).total()).isEqualTo(4);
        verify(mapper,times(2)).exactCount(q,asOf);
    }
    @Test void windowCarriesTotalExceptOnAnEmptyLaterPage() {
        for (String keyword:List.of("整租","猫 狗")) {
            var q=HomeSearchTerms.parse(keyword);
            when(mapper.countedPage(q,asOf,2,0)).thenReturn(List.of(new HomePostSearchMapper.CountedId(2,7),
                    new HomePostSearchMapper.CountedId(1,7)));
            assertThat(service.home(keyword,1,2,null).total()).isEqualTo(7);
            verify(mapper,never()).exactCount(q,asOf);
            when(mapper.countedPage(q,asOf,2,8)).thenReturn(List.of());
            when(mapper.exactCount(q,asOf)).thenReturn(7L);
            assertThat(service.home(keyword,5,2,null).total()).isEqualTo(7);
            verify(mapper).exactCount(q,asOf);
        }
    }
}
