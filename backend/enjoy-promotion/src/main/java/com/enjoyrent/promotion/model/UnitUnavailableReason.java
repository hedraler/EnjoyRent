package com.enjoyrent.promotion.model;

/** 推广所关联的出租单元不可用的原因，同时作为创作者工作台的响应编码。 */
public enum UnitUnavailableReason {
    NOT_LISTED,
    UNIT_MISSING,
    RENTED;

    /** 稳定单元号可能保留在历史版本，仅当前公开快照中的单元可发起新推广。 */
    public static UnitUnavailableReason forSnapshot(tools.jackson.databind.JsonNode snapshot, long id,
                                                     java.util.function.BooleanSupplier rented) {
        if (snapshot != null) {
            for (var item : snapshot.path("units")) {
                if (item.path("id").asLong() == id) return rented.getAsBoolean() ? RENTED : null;
            }
        }
        return UNIT_MISSING;
    }

    public String conflictMessage() {
        return switch (this) {
            case RENTED -> "该出租对象已经出租";
            case NOT_LISTED, UNIT_MISSING -> "房源未上架、正在复核或出租对象已移除";
        };
    }
}
