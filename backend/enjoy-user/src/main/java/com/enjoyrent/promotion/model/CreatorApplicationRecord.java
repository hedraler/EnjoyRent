package com.enjoyrent.promotion.model;

import com.enjoyrent.promotion.dto.CreatorApplicationContracts.SampleType;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

@Getter @Setter
public class CreatorApplicationRecord {
    private Long id;
    private long applicantUserId;
    private String username;
    private String requestId;
    private String displayName;
    private String bio;
    private SampleType sampleType;
    private Long postId;
    private String sampleTitle;
    private String sampleBody;
    private String photoIdsJson;
    private String draftTitle;
    private String draftBody;
    private String rulesVersion;
    private String status;
    private String reviewReason;
    private Instant createdAt;
    private Instant reviewedAt;
}
