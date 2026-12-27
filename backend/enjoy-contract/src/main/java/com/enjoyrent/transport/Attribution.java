package com.enjoyrent.transport;

import com.fasterxml.jackson.annotation.JsonAlias;

/** 预约创建时固定归因，之后不因新触达改写。 */
public final class Attribution {
    private Attribution(){}
    public record Source(long touchId,long postId,long cooperationId,
        @JsonAlias("promoterUserId") long creatorUserId,long arrivalFen,long dealFen,int feePerMille,String rulesVersion){}
    public record Query(long tenant,long unit,Source original){}
    public record Decision(Source source,boolean valid){}
}
