package com.enjoyrent.wallet.service;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.dto.WalletContracts.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** 房东演示充值业务服务，负责检查角色、演示环境和服务器套餐，并在事务内调用记账核心。它只产生模拟推广资金，不连接支付机构，也不能给任意其他用户充值。 */
@Service @RequiredArgsConstructor
public class WalletDemoService {
    private final WalletSimulationPolicy policy;
    private final WalletLedgerService ledger;

    /** 将服务器套餐记入当前房东账户，重复操作UUID保持原参数及原结果。 */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Transaction topUp(TopUp request,BusinessActor actor){
        actor.require("OWNER");var option=policy.require(request.packageCode());
        return ledger.simulatedTopUp(actor.userId(),option.code(),option.amountFen(),request.requestId());
    }
}
