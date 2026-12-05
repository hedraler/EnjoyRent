package com.enjoyrent.infrastructure.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.serializer.SerializationException;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import static com.enjoyrent.infrastructure.cache.TestCacheRegions.*;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessCacheTest {
    private static final String PREFIX = "test:business:";
    private static final PublicPropertyContent CONTENT = new PublicPropertyContent("窗边的房间");

    private final StringRedisTemplate redis = mock();
    private final ValueOperations<String, String> strings = mock();
    private final HashOperations<String, String, String> hashes = mock();
    private final Source source = mock();
    private AnnotationConfigApplicationContext context;
    private BusinessCache cache;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(strings);
        when(redis.<String, String>opsForHash()).thenReturn(hashes);
        context = TestCacheRegions.open(redis, source, PREFIX);
        cache = context.getBean(BusinessCache.class);
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Test
    void coldReadFillsBothLayersAndLocalHitReturnsTheSameObject() {
        when(source.content("42:7")).thenReturn(CONTENT);
        assertThat(cache.get(PUBLIC_KEY)).isSameAs(CONTENT);
        var order = inOrder(strings, source);
        order.verify(strings).get(PREFIX + PUBLIC_KEY);
        order.verify(source).content("42:7");
        order.verify(strings).set(PREFIX + PUBLIC_KEY, JSON.writeValueAsString(CONTENT), PUBLIC_TTL);

        clearInvocations(redis, strings, hashes, source);
        assertThat(cache.get(PUBLIC_KEY)).isSameAs(CONTENT);
        verifyNoInteractions(redis, strings, hashes, source);
    }

    @Test
    void redisHitsDecodeEachRegionsDtoAndPopulateLocalCache() {
        when(strings.get(PREFIX + PUBLIC_KEY)).thenReturn(JSON.writeValueAsString(CONTENT));
        when(hashes.multiGet(PREFIX + STATS_KEY, STAT_FIELDS)).thenReturn(List.of("12", "3", "5"));

        Object content = cache.get(PUBLIC_KEY);
        Object stats = cache.get(STATS_KEY);
        assertThat(content).isExactlyInstanceOf(PublicPropertyContent.class).isEqualTo(CONTENT);
        assertThat(stats).isExactlyInstanceOf(PropertyStats.class).isEqualTo(new PropertyStats(12, 3, 5));
        assertThat(cache.get(PUBLIC_KEY)).isSameAs(content);
        assertThat(cache.get(STATS_KEY)).isSameAs(stats);
        verify(strings).get(PREFIX + PUBLIC_KEY);
        verify(hashes).multiGet(PREFIX + STATS_KEY, STAT_FIELDS);
        verifyNoMoreInteractions(strings, hashes);
        verifyNoInteractions(source);
    }

    @Test
    void malformedKeysAndUnknownRegionsNeverReachStorage() {
        assertThatNullPointerException().isThrownBy(() -> cache.get(null));
        for (String key : List.of("", " ", "property.public", ":42", "property.stats:", "property.stats: ",
                "missing:42", "property.stats:0", "property.stats:-1", "property.stats:42:7",
                "property.public:42", "property.public:42:", "property.public:42:7:1", "property.public:x:7")) {
            assertThatIllegalArgumentException().as(key).isThrownBy(() -> cache.get(key));
        }
        verifyNoInteractions(redis, strings, hashes, source);
    }

    @Test
    void contextWithNoRegisteredRegionsStartsAndRejectsTheKey() {
        try (var empty = new AnnotationConfigApplicationContext()) {
            empty.getBeanFactory().registerSingleton("redis", redis);
            empty.register(BusinessCache.class);
            empty.refresh();
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> empty.getBean(BusinessCache.class).get(PUBLIC_KEY));
        }
        verifyNoInteractions(redis, source);
    }

    @Test
    void concurrentColdReadsShareOneRedisReadOneSourceLoadAndOneFill() throws Exception {
        int readers = 8;
        var start = new CyclicBarrier(readers);
        var enteredSource = new CountDownLatch(1);
        var releaseSource = new CountDownLatch(1);
        when(source.content("42:7")).thenAnswer(call -> {
            enteredSource.countDown();
            assertThat(releaseSource.await(5, SECONDS)).isTrue();
            return CONTENT;
        });

        try (var pool = Executors.newFixedThreadPool(readers)) {
            List<Future<Object>> results = new ArrayList<>();
            for (int i = 0; i < readers; i++) {
                results.add(pool.submit(() -> {
                    start.await(5, SECONDS);
                    return cache.get(PUBLIC_KEY);
                }));
            }
            try {
                assertThat(enteredSource.await(5, SECONDS)).isTrue();
            } finally {
                releaseSource.countDown();
            }
            for (var result : results) assertThat(result.get(5, SECONDS)).isSameAs(CONTENT);
        }
        verify(strings).get(PREFIX + PUBLIC_KEY);
        verify(source).content("42:7");
        verify(strings).set(PREFIX + PUBLIC_KEY, JSON.writeValueAsString(CONTENT), PUBLIC_TTL);
    }

    @Test
    void originFailureAndMissingObjectAreRetriedOnNextRead() {
        var failure = new IllegalStateException("回源查询失败");
        when(source.content("42:7")).thenThrow(failure).thenReturn(null, CONTENT);
        assertThatThrownBy(() -> cache.get(PUBLIC_KEY)).isSameAs(failure);
        assertThat(cache.get(PUBLIC_KEY)).isNull();
        assertThat(cache.get(PUBLIC_KEY)).isSameAs(CONTENT);
        verify(strings, times(3)).get(PREFIX + PUBLIC_KEY);
        verify(strings).set(PREFIX + PUBLIC_KEY, JSON.writeValueAsString(CONTENT), PUBLIC_TTL);
        verifyNoMoreInteractions(strings);
    }

    static Stream<RuntimeException> redisWriteFailures() {
        return Stream.of(new QueryTimeoutException("Redis 写入超时"), new SerializationException("DTO 编码失败"));
    }

    @ParameterizedTest
    @MethodSource("redisWriteFailures")
    void redisWriteFailureStillReturnsAndLocallyCachesSuccessfulLoad(RuntimeException writeFailure) {
        when(source.content("42:7")).thenReturn(CONTENT);
        doThrow(writeFailure).when(strings)
                .set(PREFIX + PUBLIC_KEY, JSON.writeValueAsString(CONTENT), PUBLIC_TTL);
        assertThat(cache.get(PUBLIC_KEY)).isSameAs(CONTENT);
        assertThat(cache.get(PUBLIC_KEY)).isSameAs(CONTENT);
        verify(source).content("42:7");
        verify(strings).get(PREFIX + PUBLIC_KEY);
    }

    static Stream<DataAccessException> redisReadFailures() {
        return Stream.of(new RedisConnectionFailureException("Redis 连接失败"), new QueryTimeoutException("Redis 读取超时"));
    }

    @ParameterizedTest
    @MethodSource("redisReadFailures")
    void redisOutageBoundsConcurrentFallbackAndReleasesPermitAfterSourceFailure(DataAccessException unavailable)
            throws Exception {
        when(strings.get(anyString())).thenThrow(unavailable);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var failure = new IllegalStateException("回源查询失败");
        when(source.content("42:7")).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(5, SECONDS)).isTrue();
            throw failure;
        });
        when(source.content("43:7")).thenReturn(CONTENT);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(() -> cache.get(PUBLIC_KEY));
            try {
                assertThat(entered.await(5, SECONDS)).isTrue();
                assertThatThrownBy(() -> cache.get("property.public:43:7")).isSameAs(unavailable);
                verify(source, never()).content("43:7");
            } finally {
                release.countDown();
            }
            assertThatThrownBy(() -> first.get(5, SECONDS)).hasCause(failure);
        }
        assertThat(cache.get("property.public:43:7")).isSameAs(CONTENT);
        assertThat(cache.get("property.public:43:7")).isSameAs(CONTENT);
        verify(source).content("43:7");
    }
}
