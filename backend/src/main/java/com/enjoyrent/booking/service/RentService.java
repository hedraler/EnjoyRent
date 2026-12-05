package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.service.PromotionService;
import com.enjoyrent.wallet.service.WalletSimulationPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 分期租金的模拟付款服务，按账单固定金额收款并保存不可改删凭据。首期付款、预约款抵扣、成交确认及推广奖励在同一事务提交，租金与推广钱包分账。 */
@Service @RequiredArgsConstructor @Transactional(isolation=Isolation.READ_COMMITTED)
public class RentService {
    private final BusinessStore db;
    private final ContractService contracts;
    private final LeaseService leases;
    private final DepositService deposits;
    private final WalletSimulationPolicy simulation;
    private final PromotionService promotion;

    /** 租客主动支付最早未付账单，金额、收款人和预约款抵扣均取服务端数据。 */
    public Contract pay(long billId,Pay input,BusinessActor actor){
        if(!simulation.enabled())throw forbidden();
        var initial=db.one("SELECT contract_id FROM rent_bill WHERE id=?",billId);if(initial==null)throw missing();
        var contract=contracts.lock(initial.number("contract_id"));if(actor.userId()!=contract.number("tenant_user_id"))throw missing();
        var bill=db.one("SELECT * FROM rent_bill WHERE id=? FOR UPDATE",billId);
        var request=db.one("SELECT bill_id FROM rent_payment WHERE tenant_user_id=? AND request_id=?",actor.userId(),input.requestId().toString());
        if(request!=null && request.number("bill_id")!=billId)throw conflict("同一付款标识不能用于另一张账单");
        if(bill.text("status").equals("PAID"))return contracts.detail(contract.number("id"),actor);
        if(!bill.text("status").equals("PENDING"))throw conflict("账单已关闭");
        boolean first=bill.number("period_no")==1;
        var intent=db.one("SELECT status FROM lease_intent WHERE id=?",contract.number("intent_id"));
        if(first){
            if(!contract.text("status").equals("SIGNED") || !intent.text("status").equals("DRAFT") || expired(contract.time("deadline"),Instant.now()))throw conflict("请先签署合同，并在截止前支付首期租金");
        }else if(!java.util.Set.of("ACTIVE","ENDED").contains(contract.text("status")) || !java.util.Set.of("ACTIVE","ENDED").contains(intent.text("status")))throw conflict("合同尚未生效或已关闭");
        if(db.count("SELECT COUNT(*) FROM rent_bill WHERE contract_id=? AND period_no<? AND status<>'PAID'",contract.number("id"),bill.number("period_no"))>0)throw conflict("请先支付前一期账单");
        long credit=0;Long depositTransaction=null;
        if(first){var payment=db.one("SELECT status FROM booking_payment WHERE booking_id=? FOR UPDATE",contract.number("booking_id"));
            if(payment!=null && payment.text("status").equals("PAID")){
                if(bill.number("amount_fen")<DepositService.AMOUNT_FEN)throw conflict("首期金额不足以抵扣预约款，请联系房东调整合同");
                credit=DepositService.AMOUNT_FEN;
            }
        }
        if(input.expectedDepositCredit()!=null && input.expectedDepositCredit()!=(credit>0))throw conflict("预约款抵扣已变化，请核对最新实付金额后再确认");
        if(credit>0){
            deposits.dispose(contract.number("booking_id"),"RENT_CREDIT","线上合同首期租金抵扣预约款");
            depositTransaction=db.one("SELECT id FROM deposit_transaction WHERE booking_id=? AND kind='RENT_CREDIT'",contract.number("booking_id")).number("id");
        }
        long gross=bill.number("amount_fen");
        db.insert("INSERT INTO rent_payment(bill_id,tenant_user_id,owner_user_id,request_id,amount_fen,credit_fen,paid_fen,deposit_transaction_id) VALUES(?,?,?,?,?,?,?,?)",billId,actor.userId(),contract.number("owner_user_id"),input.requestId().toString(),gross,credit,Math.subtractExact(gross,credit),depositTransaction);
        db.update("UPDATE rent_bill SET status='PAID',paid_at=UTC_TIMESTAMP(3) WHERE id=?",billId);
        if(first)leases.activateFromContract(contract.number("intent_id"));
        promotion.event(actor,"RENT_BILL",billId,"SIMULATED_PAY","本期租金已模拟支付，金额和预约款抵扣由服务器确定");return contracts.detail(contract.number("id"),actor);
    }

    /** 到期未付账单只通知一次，不自动扣款、不自动判责或加收费用。 */
    public void remind(long billId){
        var initial=db.one("SELECT contract_id FROM rent_bill WHERE id=?",billId);if(initial==null)return;
        var contract=contracts.lock(initial.number("contract_id"));var bill=db.one("SELECT * FROM rent_bill WHERE id=? FOR UPDATE",billId);
        if(!java.util.Set.of("ACTIVE","ENDED").contains(contract.text("status")) || !bill.text("status").equals("PENDING") || bill.time("notified_at")!=null || !expired(bill.time("due_at"),Instant.now()))return;
        db.update("UPDATE rent_bill SET notified_at=UTC_TIMESTAMP(3) WHERE id=?",billId);promotion.systemEvent("RENT_BILL",billId,"DUE","租金账单已到付款日期，请租客主动支付");
    }

    /** 租期自然结束后释放出租单元，保留未付账单和历史付款供后续处理。 */
    public void endDue(long contractId){
        var contract=contracts.lock(contractId);
        if(!contract.text("status").equals("ACTIVE") || LocalDate.parse(contract.text("end_date")).isAfter(LocalDate.now(ContractService.RENT_ZONE)))return;
        db.update("UPDATE lease_contract SET status='ENDED',version=version+1 WHERE id=?",contractId);
        db.update("UPDATE lease_intent SET status='ENDED',version=version+1 WHERE id=? AND status='ACTIVE'",contract.number("intent_id"));
        promotion.unitEligibilityChanged(contract.number("unit_id"));
        promotion.systemEvent("CONTRACT",contractId,"END_DUE","合同租期已结束，出租单元已释放，历史账单保留");
    }
}
