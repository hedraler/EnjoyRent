package com.enjoyrent.wallet.model;

import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 业务资金预留记录，按账户、奖励用途和业务标识唯一保存。关联预留与释放流水供后续预约和租赁事务使用，不代表奖励已成立或已结算。 */
@Getter @Setter
public class WalletReservation {
    private Long id;
    private Long accountId;
    private String purpose;
    private String businessKey;
    private Long amountFen;
    private String status;
    private String settlementKey;
    private Long reserveTransactionId;
    private Long releaseTransactionId;
    private Instant createdAt;
    private Instant releasedAt;
}
