package com.enjoyrent.wallet.model;

import lombok.Getter;
import lombok.Setter;

/** 推广资金账户的余额投影，保存可用、冻结金额及并发版本。用户余额非负，模拟资金对手账户允许负余额，所有金额必须由平衡流水解释。 */
@Getter @Setter
public class WalletAccount {
    private Long id;
    private String accountCode;
    private Long ownerUserId;
    private String accountType;
    private String currency;
    private Long availableFen;
    private Long frozenFen;
    private Long version;
}
