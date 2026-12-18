package com.enjoyrent.promotion.model;

/** 找房查询的已校验筛选条件，供结果及总数查询共享，保证SQL分页前筛选口径一致。 */
public record DiscoveryFilter(
        String province,
        String city,
        String district,
        String keyword,
        String rentalMode,
        Long minRentFen,
        Long maxRentFen,
        String sort,
        java.time.LocalDateTime asOf,
        boolean provinceSpecified,
        boolean citySpecified,
        boolean districtSpecified,
        boolean keywordSpecified) {}
