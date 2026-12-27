package com.enjoyrent.coupon;

import com.enjoyrent.common.business.BusinessStore.Row;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.enjoyrent.coupon.CouponRules.*;
import static org.assertj.core.api.Assertions.*;

class CouponRulesTest {
    static final Instant NOW = Instant.parse("2026-12-18T13:14:00Z");

    Row ticket(boolean used, int seconds, long owner, long threshold, long value) {
        var values = new HashMap<String, Object>();
        if (used) values.put("used_at", Timestamp.from(NOW.minusSeconds(1)));
        values.put("use_until", Timestamp.from(NOW.plusSeconds(seconds)));
        values.put("owner_user_id", owner);
        values.put("threshold_fen", threshold);
        values.put("discount_fen", value);
        return new Row(values);
    }

    @ParameterizedTest
    @CsvSource({
        "true, 0, false, false, 11, 310000, 5000, USED",
        "false, 0, false, false, 11, 310000, 5000, EXPIRED",
        "false, 1, false, false, 11, 310000, 5000, NOT_FIRST",
        "false, 1, true, false, 11, 310000, 5000, BILL_CLOSED",
        "false, 1, true, true, 11, 310000, 5000, OWNER_MISMATCH",
        "false, 1, true, true, 10, 310000, 5000, BELOW_THRESHOLD",
        "false, 1, true, true, 10, 300000, 300000, FULL_CREDIT",
        "false, 1, true, true, 10, 300000, 5000, ELIGIBLE"
    })
    void eligibilityHasStablePrecedence(boolean used, int left, boolean first, boolean payable,
                                        long owner, long threshold, long credit, Reason expected) {
        var bill = new Bill(10, 300000, credit, first, payable);
        Quote result = quote(bill, ticket(used, left, owner, threshold, 20000), NOW);
        assertThat(result.code()).isEqualTo(expected);
        assertThat(result.payableFen() + result.discountFen() + credit).isEqualTo(300000);
        if (expected == Reason.ELIGIBLE) {
            assertThat(result.require()).isEqualTo(20000);
            assertThat(result.payableFen()).isEqualTo(275000);
        } else if (expected == Reason.FULL_CREDIT) {
            assertThat(result.eligible()).isFalse();
            assertThat(result.require()).isZero();
        } else {
            assertThat(result.discountFen()).isZero();
            assertThatThrownBy(result::require).isInstanceOf(RuntimeException.class);
        }
    }

    @Test void discountAndCreditCannotExceedTheBill() {
        var coupon = ticket(false, 1, 10, 8000, 20000);
        var bill = new Bill(10, 8000, 5000, true, true);
        assertThat(quote(bill, coupon, NOW).require()).isEqualTo(3000);
        assertThatThrownBy(() -> new Bill(10, 1000, 1001, true, true)).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> quote(bill, null, NOW)).isInstanceOf(RuntimeException.class);
    }
}
