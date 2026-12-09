package com.enjoyrent.promotion.ranking;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;

class HomeSearchTermsTest {
    @Test void separatesKnownWordsAndPreservesUnknownRuns() {
        var joined = HomeSearchTerms.parse("地铁通勤");
        assertThat(joined.terms()).containsExactly("地铁", "通勤");
        assertThat(HomeSearchTerms.parse("地铁  通勤").terms()).isEqualTo(joined.terms());
        assertThat(HomeSearchTerms.parse("西溪地铁站附近绿道").terms()).containsExactly("西溪","地铁站","附近绿道");
        assertThat(HomeSearchTerms.parse("＋地铁 -通勤* \"地铁\" @２").booleanQuery()).isEqualTo("\"地铁\" \"通勤\"");
        assertThat(HomeSearchTerms.parse("LoFt loft 𠀀").terms()).containsExactly("loft","𠀀");
        assertThat(HomeSearchTerms.parse("猫 𠀀").booleanQuery()).isEmpty();
    }

    @Test void distinguishesEmptyFromNonemptyInvalidInput() {
        assertThat(HomeSearchTerms.parse("  \t").terms()).isEmpty();
        assertThatThrownBy(() -> HomeSearchTerms.parse("-*（）！")).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("请输入关键词");
        assertThatNoException().isThrownBy(() -> HomeSearchTerms.parse("房".repeat(100)));
        assertThatThrownBy(() -> HomeSearchTerms.parse("房".repeat(101))).hasMessageContaining("搜索词过长");
    }
}
