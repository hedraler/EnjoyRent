package com.enjoyrent.support.profile;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;

/** 使用注册日期的上海日历周年。2 月 29 日注册在平年到 3 月 1 日满周年。 */
public record MembershipAge(LocalDate joinedOn,int years) {
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");

    public static MembershipAge at(Instant registeredAt,Instant now) {
        LocalDate joined=registeredAt.atZone(ZONE).toLocalDate();
        LocalDate today=now.atZone(ZONE).toLocalDate();
        return new MembershipAge(joined,Math.max(0,Period.between(joined,today).getYears()));
    }
}
