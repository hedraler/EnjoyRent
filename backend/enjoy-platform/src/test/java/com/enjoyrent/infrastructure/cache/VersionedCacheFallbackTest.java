package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.infrastructure.cache.VersionedCacheLoader.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VersionedCacheFallbackTest {
    private static final Snapshot<String> PUBLISHED = new Snapshot<>(17, "published");
    private static final Snapshot<String> HIDDEN = new Snapshot<>(18, null);
    private final VersionedCacheLoader<String> loader = mock();
    private final VersionedRedisStore redis = mock();
    private final Semaphore permit = new Semaphore(1);
    private VersionedRegion<String> region;

    @BeforeEach
    void setUp() {
        when(loader.localTtl()).thenReturn(Duration.ofMinutes(1));
        when(loader.maximumWeight()).thenReturn(100L);
        region = new VersionedRegion<>(loader, redis, "test:", BusinessCache.Mode.TWO_LEVEL, permit, ignored -> {});
    }

    private void disconnectRedis() {
        when(redis.read("test:42", List.of())).thenThrow(
                new VersionedRedisStore.Unavailable(new QueryTimeoutException("test timeout")));
    }

    @Test
    void hideDuringRedisOutageDiscardsOldFallbackAndReadsFreshSnapshotWithoutFilling() throws Exception {
        disconnectRedis();
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(loader.load(42)).thenAnswer(call -> {
            entered.countDown();
            assertThat(resume.await(5, SECONDS)).isTrue();
            return PUBLISHED;
        }).thenReturn(HIDDEN);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(() -> region.get(42));
            try {
                assertThat(entered.await(5, SECONDS)).isTrue();
                region.advance(42, 18);
            } finally { resume.countDown(); }
            assertThat(pending.get(5, SECONDS)).isNull();
        }
        verify(loader, times(2)).load(42);
        assertThat(region.localVersion(42)).isEqualTo(18);
        // A successful outage read with a value must also leave the L1 entry empty.
        doReturn(new Snapshot<>(19, "republished")).when(loader).load(42);
        assertThat(region.get(42)).isEqualTo("republished");
        assertThat(region.get(42)).isEqualTo("republished");
        verify(loader, times(4)).load(42);
        verify(redis, times(4)).read("test:42", List.of());
        verifyNoMoreInteractions(redis);
        assertThat(permit.availablePermits()).isOne();
    }

    @Test
    void snapshotBelowAlreadyKnownFloorNeverEscapesEvenWhenRedisRemainsDown() {
        disconnectRedis();
        region.advance(42, 18);
        when(loader.load(42)).thenReturn(PUBLISHED);
        assertThatThrownBy(() -> region.get(42)).isInstanceOfSatisfying(ResponseStatusException.class,
                failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verify(loader, times(7)).load(42);
        doReturn(HIDDEN).when(loader).load(42);
        assertThat(region.get(42)).isNull();
        assertThat(permit.availablePermits()).isOne();
    }

    @Test
    void lastUncachedReadRejectsSameVersionSlotRecreatedDuringItsSnapshot() {
        region.advance(42, 17);
        when(redis.read("test:42", List.of())).thenReturn(new VersionedRedisStore.Entry(17, List.of()));
        // Each conditional Redis fill loses its marker and consumes one ordinary retry.
        when(redis.fill("test:42", 17, PUBLISHED, loader, List.of())).thenReturn(-1L);
        var reads = new AtomicInteger();
        when(loader.load(42)).thenAnswer(call -> {
            if (reads.incrementAndGet() == 7) {
                region.clear();
                region.advance(42, 17);
            }
            return PUBLISHED;
        });
        assertThatThrownBy(() -> region.get(42)).isInstanceOfSatisfying(ResponseStatusException.class,
                failure -> assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(reads).hasValue(7);
        assertThat(permit.availablePermits()).isOne();
    }
}
