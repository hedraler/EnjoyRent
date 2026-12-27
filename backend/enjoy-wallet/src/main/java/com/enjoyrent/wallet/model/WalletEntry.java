package com.enjoyrent.wallet.model;

import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 资金分录，记录指定账户余额桶的有符号变化及变化后金额。每笔当前业务有两条金额相抵的分录，数据库触发器禁止修改和删除已提交记录。 */
@Getter @Setter
public class WalletEntry {
    private Long id;
    private Long transactionId;
    private Long accountId;
    private Integer entryNumber;
    private String bucket;
    private Long deltaFen;
    private Long balanceAfter;
    private Instant createdAt;
}
