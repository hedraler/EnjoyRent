package com.enjoyrent.infrastructure.shard;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

class UserShardsTest {
    @ParameterizedTest @CsvSource({"1,107", "2,212", "3,78", "128,39", "255,149", "256,81", "999999,147", "2147483648,57", "9223372036854775807,179"})
    void decimalUtf8MatchesThePythonImporter(long user, int expected) {
        assertEquals(expected, UserShards.bucket(user));
    }

    @Test void missingShardKeyCannotBecomeAFullScan() {
        assertThrows(IllegalArgumentException.class, () -> UserShards.bucket(0));
        assertThrows(IllegalArgumentException.class, () -> UserShards.bucket(-1));
    }
}
