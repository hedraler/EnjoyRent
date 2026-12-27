package com.enjoyrent.booking.controller;

import com.enjoyrent.booking.service.FundsJobs;
import com.enjoyrent.booking.service.TradeReservations;
import com.enjoyrent.common.api.ApiResponse;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.transport.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.forbidden;

@RestController
@RequiredArgsConstructor
public class TradeOperations {
    private final BusinessStore db;
    private final TransactionTemplate local;
    private final FundsJobs jobs;

    @PostMapping("/internal/overview")
    public long[] overview(){
        InternalClient.require("user");
        if(!Delegation.actor().roles().contains("ADMIN"))throw forbidden();
        return new long[]{
            db.count("SELECT COUNT(*) FROM booking WHERE status='REVIEW'"),
            db.count("SELECT COUNT(*) FROM lease_intent WHERE status IN ('REVIEW','DISPUTED')"),
            db.count("SELECT COUNT(*) FROM reward_claim WHERE status='DISPUTED'"),
            db.count("SELECT COUNT(*) FROM support_case WHERE status='OPEN'"),
            db.count("SELECT COUNT(*) FROM booking"),
            db.count("SELECT COUNT(*) FROM lease_contract WHERE status='ACTIVE'"),
            db.count("SELECT COUNT(*) FROM reward_claim WHERE status='WAITING'")};
    }

    private final TradeReservations reservations;

    @GetMapping("/api/admin/settlement-jobs")
    public ApiResponse<List<Map<String,Object>>> unresolved(){
        return ApiResponse.success(db.list("""
            SELECT operation_id,reward_id,state,tries,next_at FROM funds_job WHERE state<>'DONE'
            UNION ALL
            SELECT t.operation_id,t.target_id,t.state,t.failures,
                   CASE WHEN t.state='CONFIRM' THEN COALESCE(l.retry_at,t.next_at) ELSE t.next_at END
            FROM trade_attempt t LEFT JOIN inventory_link l ON l.operation_id=t.operation_id
            WHERE t.state IN ('PREPARE','CONFIRM','ABORT')
            UNION ALL
            SELECT l.operation_id,l.subject,'INVENTORY',0,l.retry_at
            FROM inventory_link l LEFT JOIN trade_attempt t ON t.operation_id=l.operation_id
            WHERE l.applied<>l.revision AND (t.operation_id IS NULL OR t.state='DONE')
            ORDER BY next_at,operation_id LIMIT 200
            """).stream().map(BusinessStore.Row::values).toList());
    }

    /** 重试仅复用已持久化的操作号。钱包和房源调用都在本地事务完成后发出。 */
    @PostMapping("/api/admin/settlement-jobs/{key}/retry")
    public ApiResponse<Void> retry(@PathVariable String key){
        int updated = local.execute(t -> db.update("""
            UPDATE funds_job SET state='PENDING',next_at=CURRENT_TIMESTAMP(3),tries=0
            WHERE operation_id=? AND state IN ('PENDING','REVIEW')
            """, key));
        if (updated == 1) jobs.deliver(key);
        else reservations.retry(key);
        return ApiResponse.success();
    }
}
