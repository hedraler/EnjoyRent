package com.enjoyrent.support.profile;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class MembershipAgeTest {
    @Test void usesShanghaiCalendarDateAtTheAnniversary() {
        Instant joined=Instant.parse("2024-12-07T16:10:00Z");
        assertThat(MembershipAge.at(joined,Instant.parse("2025-12-07T15:59:59Z")))
                .isEqualTo(new MembershipAge(LocalDate.of(2024,12,8),0));
        assertThat(MembershipAge.at(joined,Instant.parse("2025-12-07T16:00:00Z")).years()).isOne();
        assertThat(MembershipAge.at(joined,Instant.parse("2026-12-07T16:00:00Z")).years()).isEqualTo(2);
    }

    @Test void leapDayCompletesItsFirstYearOnMarchFirst() {
        Instant joined=Instant.parse("2024-02-28T18:00:00Z");
        assertThat(MembershipAge.at(joined,Instant.parse("2025-02-28T15:59:59Z")).years()).isZero();
        assertThat(MembershipAge.at(joined,Instant.parse("2025-02-28T16:00:00Z")).years()).isOne();
    }
}
