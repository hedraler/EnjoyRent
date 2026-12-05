package com.enjoyrent.wallet;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Clock;
import java.time.Duration;

/** MySQL and Broker run on the same development VM. Align the payment clock in this test JVM only. */
@TestConfiguration(proxyBeanMethods = false)
class BookingMqTestClock {
    @Bean Clock bookingPaymentClock(JdbcTemplate db) {
        var local = Clock.systemUTC();
        long begin = local.millis();
        long vm = db.queryForObject("SELECT UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000", Long.class);
        long offset = vm - (begin + (local.millis() - begin) / 2);
        System.out.println("BOOKING_TEST_PAYMENT_CLOCK_OFFSET_MS=" + offset);
        return Clock.offset(local, Duration.ofMillis(offset));
    }
}
