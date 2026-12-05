package com.enjoyrent.promotion.model;

import java.time.Instant;

/** 仅由认证身份和校验后的白名单条件构造，所有查询共用同一时刻。 */
public record CreatorDiscoveryQuery(long userId, String city, String district, String mode,
        Long minRentFen, Long maxRentFen, String keyword, boolean includePast, String sort, Instant now) {}
