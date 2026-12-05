package com.enjoyrent.booking.mq;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** 与业务行 TIMESTAMP(3) 使用完全相同的时间，重排后得到新的投递键。 */
public record WorkflowDeadline(Kind kind, long id, Instant expectedAt) {
    public enum Kind { INTENT_DUE, REWARD_DUE }

    public WorkflowDeadline {
        Objects.requireNonNull(kind);
        if (id <= 0) throw new IllegalArgumentException("Invalid workflow ID");
        expectedAt = expectedAt.truncatedTo(ChronoUnit.MILLIS);
    }

    public String key() {
        return kind.name() + ":" + id + ":" + expectedAt.toEpochMilli();
    }
}
