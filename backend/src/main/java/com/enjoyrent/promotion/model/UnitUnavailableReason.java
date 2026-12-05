package com.enjoyrent.promotion.model;

/** 推广所关联的出租单元不可用的原因，同时作为创作者工作台的响应编码。 */
public enum UnitUnavailableReason {
    NOT_LISTED,
    UNIT_MISSING,
    RENTED;

    public String conflictMessage() {
        return switch (this) {
            case RENTED -> "该出租对象已经出租";
            case NOT_LISTED, UNIT_MISSING -> "房源未上架、正在复核或出租对象已移除";
        };
    }
}
