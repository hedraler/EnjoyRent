package com.enjoyrent.promotion.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class CreatorApplicationContracts {
    private CreatorApplicationContracts() {}

    public enum SampleType { DRAFT, POST }

    public record Submit(@NotBlank @Size(max=40) String displayName, @Size(max=500) String bio,
                         @AssertTrue boolean agreeRules, @NotNull SampleType sampleType,
                         @Size(max=100) String draftTitle, @Size(max=5000) String draftBody,
                         @Positive Long postId, @NotNull UUID requestId) {}

    public record Review(@NotNull Boolean approve, @Size(max=500) String reason) {}

    public record SamplePost(long id, String title, String body, List<Long> photoFileIds, Instant createdAt) {}

    public record Application(long id, long applicantUserId, String username, String displayName, String bio,
                              SampleType sampleType, Long postId, String sampleTitle, String sampleBody,
                              List<Long> photoFileIds, String draftTitle, String draftBody, boolean agreeRules,
                              String rulesVersion, String status, String reviewReason, Instant createdAt, Instant reviewedAt) {}
}
