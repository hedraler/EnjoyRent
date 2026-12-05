package com.enjoyrent.promotion.model;

import lombok.Getter;
import lombok.Setter;

/** 创作者概览聚合查询结果，仅供Mapper到Service转换，不直接作为HTTP响应。 */
@Getter
@Setter
public class CreatorOverviewRecord {
    private long publishedCount;
    private long normalCount;
    private long promotionCount;
    private long activeCooperations;
    private long expiringCooperations;
    private long pendingOffers;
    private long settledNetFen;
}
