package com.enjoyrent.wallet.controller;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.transport.*;
import com.enjoyrent.wallet.service.WalletQueryService;
import com.enjoyrent.common.business.DatabaseDialect;
import org.springframework.beans.factory.annotation.Value;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class OwnerBudget {
    private final WalletQueryService wallets;
    private final DatabaseDialect dialect;
    @Value("${ms.workspace.summaries:false}")
    private boolean summaries;

    @PostMapping("/internal/workspace/budget")
    public Workspace.Summary summary(Authentication auth){
        InternalClient.require("trade");
        var actor=BusinessActor.from(auth);
        actor.require("OWNER");
        // One SELECT already sees a consistent PostgreSQL row. Multi-read
        // reconciliation and all ledger updates keep their own transactions.
        var s=summaries && dialect.postgres()
                ? wallets.workspaceSummary(actor) : wallets.summary(actor);
        return new Workspace.Summary(s.accountId(),s.currency(),s.availableFen(),s.frozenFen(),s.version());
    }
}
