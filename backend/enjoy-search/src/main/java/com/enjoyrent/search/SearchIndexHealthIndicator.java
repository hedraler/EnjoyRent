package com.enjoyrent.search;

import com.enjoyrent.common.business.BusinessStore;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.health.contributor.*;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
final class SearchIndexHealthIndicator implements HealthIndicator {
    private final BusinessStore db;
    private final ElasticIndex es;

    @Override public Health health() {
        try {
            for (String kind : List.of("posts","units")) {
                String generation=es.active(kind);
                if (generation==null || db.count("SELECT COUNT(*) FROM index_generation " +
                        "WHERE kind=? AND phase='LIVE' AND generation=?",kind,generation)!=1) return Health.down().build();
            }
            return Health.up().build();
        } catch (RuntimeException failure) {
            return Health.down().build();
        }
    }
}
