package com.enjoyrent.transport;

import java.math.BigDecimal;
import java.time.Instant;

/** 仅供签名房东委托使用的展示契约，不得作为操作授权凭据。 */
public final class Workspace {
    private Workspace() {}
    public record Home(long propertyId, Long unitId, String title, String unit, String city, String district,
                       String address, String mode, BigDecimal area, Long rentFen, int units, Long photoId) {}

    public record Option(long id, String name, String title, String address, Long photo) {}
    public record LastContact(long tenant, long message, Instant at) {}
    public record Summary(Long accountId, String currency, long availableFen, long frozenFen, long version) {}
    public record Revenue(long reward, long creator, long net, long revision) {}
}
