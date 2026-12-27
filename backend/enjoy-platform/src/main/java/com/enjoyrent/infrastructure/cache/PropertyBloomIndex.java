package com.enjoyrent.infrastructure.cache;

import java.util.List;

/** A plan pins the publication epoch, active generation and original high-water mark. */
public interface PropertyBloomIndex {
    enum Decision { ABSENT, POSSIBLE, OUTSIDE, UNREADY, PAUSED }
    record Plan(String epoch, String generation, String high, boolean healthy) {
        public long confirmedHigh() { return healthy ? Long.parseLong(high) : 0; }
    }

    Decision check(long id);
    void created(long id);
    Plan plan();
    String prepare(Plan plan);
    boolean batch(Plan plan, String generation, List<Long> ids);
    boolean publish(Plan plan, String generation, long high);
    String pauseForImport();
    boolean resumeAfterImport(String token);
}
