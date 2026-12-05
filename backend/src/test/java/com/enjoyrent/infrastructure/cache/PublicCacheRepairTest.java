package com.enjoyrent.infrastructure.cache;

import com.enjoyrent.catalog.cache.PropertyPublicLoader;
import com.enjoyrent.catalog.cache.PublicPropertyContent;
import com.enjoyrent.catalog.mapper.PropertyMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class PublicCacheRepairTest {
    private static final String JSON = """
            {"id":42,"ownerUserId":1,"version":17,"revisionNumber":1,"rentalMode":"WHOLE","title":"测试房源",
            "city":"测试市","district":"测试区","community":"测试小区","description":"介绍","photoFileIds":[9],
            "units":[{"id":123,"code":"WHOLE","name":"整套","area":50,"monthlyRentFen":100000}],
            "updatedAt":"2025-01-01T00:00:00Z"}
            """;
    private final JsonMapper json = JsonMapper.builder().build();
    private final PropertyMapper properties = mock();
    private final PropertyPublicLoader loader = spy(new PropertyPublicLoader(properties, mock(), json));
    private final VersionedRedisStore redis = mock();
    private final VersionedRegion<PublicPropertyContent> region = new VersionedRegion<>(loader, redis, "test:",
            BusinessCache.Mode.TWO_LEVEL, new Semaphore(1), ignored -> {});

    static Stream<String> damaged() {
        return Stream.of("{", "null", "[]", JSON.replace("\"id\":42", "\"id\":99"),
                JSON.replace("\"version\":17,", ""), JSON.replace("\"photoFileIds\":[9]", "\"photoFileIds\":null"),
                JSON.replace("\"id\":123,", ""), JSON.replace("\"title\":\"测试房源\",", ""));
    }

    @ParameterizedTest
    @MethodSource("damaged")
    void malformedOrMisaddressedSharedValueIsReplacedFromPrimary(String damaged) {
        var primary = new VersionedCacheLoader.Snapshot<>(17, json.readValue(JSON, PublicPropertyContent.class));
        when(redis.read("test:42", List.of())).thenReturn(new VersionedRedisStore.Entry(17, List.of(damaged)));
        doReturn(primary).when(loader).load(42);
        when(redis.fill("test:42", 17, primary, loader, List.of())).thenReturn(null);
        assertThat(region.get(42)).isSameAs(primary.value());
        assertThat(region.get(42)).isSameAs(primary.value());
        verify(loader).load(42);
        verify(redis).fill("test:42", 17, primary, loader, List.of());
    }

    @Test
    void malformedPrimarySnapshotStillRaisesItsNormalError() {
        when(redis.read("test:42", List.of())).thenReturn(new VersionedRedisStore.Entry(17, List.of("{")));
        when(properties.currentPublication(42)).thenReturn(new PropertyMapper.PublicationSnapshot(
                42, 1, 17, 1, true, Instant.EPOCH, "{"));
        assertThatThrownBy(() -> region.get(42)).isInstanceOf(StreamReadException.class);
        verify(redis, only()).read("test:42", List.of());
    }

    @Test
    void validSharedDtoIsAccepted() {
        when(redis.read("test:42", List.of())).thenReturn(new VersionedRedisStore.Entry(17, List.of(JSON)));
        assertThat(region.get(42)).isEqualTo(json.readValue(JSON, PublicPropertyContent.class));
        verifyNoInteractions(properties);
    }
}
