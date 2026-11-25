package com.enjoyrent.wallet.model;

import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 已完成的资金业务流水，保存幂等标识、请求摘要、金额和操作后的用户余额。只在同一数据库事务内新增，不存在可被改写的处理中流水。 */
@Getter @Setter
public class WalletTransaction {
    private Long id;
    private String operationKey;
    private String requestHash;
    private Long accountId;
    private String kind;
    private String businessType;
    private String businessKey;
    private Long amountFen;
    private Long availableAfter;
    private Long frozenAfter;
    private String note;
    private Instant createdAt;
}
