package com.enjoyrent.transport;

import java.time.Instant;
import java.util.List;

/** 业务主键的命名空间是所属服务。保留旧库编号，对新记录使用 service 和 id 联合定位。 */
public final class AuditTrail {
    private AuditTrail() {}
    public record Event(String service,long id,Long actorUserId,String actorKind,String subjectType,
                        long subjectId,String action,String detail,Instant createdAt) {}
    public record Cursor(Instant before,long id,int size) {}
    public record Batch(List<Event> items,long total) {}
}
