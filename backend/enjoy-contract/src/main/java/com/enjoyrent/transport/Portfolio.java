package com.enjoyrent.transport;

import java.time.Instant;
import java.util.List;

public record Portfolio(List<Sample> items,long total) {
    public static final String RULES="2026-11-independent";
    public record Query(String search,Long id,int page,int size) {}
    public record Sample(long id,String title,String body,String photoIdsJson,Instant createdAt) {}
}
