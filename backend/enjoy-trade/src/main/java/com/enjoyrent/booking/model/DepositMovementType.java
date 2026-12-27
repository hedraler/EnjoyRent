package com.enjoyrent.booking.model;

/** 预约款动账业务类型，与数据库 ENUM 使用相同名称，独立于付款状态和推广钱包类型。 */
public enum DepositMovementType {
    PAY,
    REFUND,
    RENT_CREDIT,
    COMPENSATE
}
