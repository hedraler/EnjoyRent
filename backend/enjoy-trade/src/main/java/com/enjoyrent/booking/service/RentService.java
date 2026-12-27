package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.ContractContracts.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.coupon.CouponRules;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 分期租金的模拟付款服务，按账单固定金额收款并保存不可改删凭据。首期付款、预约款抵扣、成交确认及推广奖励在同一事务提交，租金与推广钱包分账。 */
@Service @RequiredArgsConstructor @Transactional(isolation=Isolation.READ_COMMITTED)
public class RentService {
    private final BusinessStore db;
    private final com.enjoyrent.statement.PersonalEntries entries;
    private final ContractService contracts;
    private final LeaseService leases;
    private final DepositService deposits;
    private final DemoPolicy simulation;
    private final TradeDrill drill;
    private final TradeFacts promotion;
    private final TradeDirectory directory;
    private final TradeReservations coordination;

    /** 租客主动支付最早未付账单，金额、收款人和预约款抵扣均取服务端数据。 */
    @Transactional(propagation=Propagation.NEVER)
    public Contract pay(long billId,Pay input,BusinessActor actor){
        if(!simulation.enabled())throw forbidden();
        var pending=db.one("""
            SELECT b.period_no,b.status,c.unit_id,c.intent_id,c.owner_user_id FROM rent_bill b
            JOIN lease_contract c ON b.contract_id=c.id WHERE b.id=? AND c.tenant_user_id=?
            """,billId,actor.userId());
        if(pending==null)throw missing();
        if(pending.number("period_no")!=1 || !"PENDING".equals(pending.text("status")))
            return coordination.transaction(()->payLocal(billId,input,actor));
        long unit=pending.number("unit_id");
        var home=directory.unit(unit);
        if(home.owner()!=pending.number("owner_user_id"))throw conflict("房源归属已变更");
        return coordination.run("LEASE:"+unit,"LEASE",unit,actor.userId(),home,null,()->{},p->
            new TradeReservations.Commit<>(payLocal(billId,input,actor),pending.number("intent_id")));
    }

    private Contract payLocal(long billId,Pay input,BusinessActor actor){
        if(!simulation.enabled())throw forbidden();
        var initial=db.one("SELECT contract_id FROM rent_bill WHERE id=?",billId);if(initial==null)throw missing();
        var contract=contracts.lock(initial.number("contract_id"));if(actor.userId()!=contract.number("tenant_user_id"))throw missing();
        var bill=db.one("SELECT * FROM rent_bill WHERE id=? FOR UPDATE",billId);
        if(input.couponId()!=null && input.expectedPaidFen()==null)throw conflict("使用优惠券须核对实付金额");
        var request=db.one("SELECT bill_id FROM rent_payment WHERE tenant_user_id=? AND request_id=?",actor.userId(),input.requestId().toString());
        if(request!=null && request.number("bill_id")!=billId)throw conflict("同一付款标识不能用于另一张账单");
        if(bill.text("status").equals("PAID")){
            var receipt=db.one("SELECT paid_fen,coupon_id,amount_fen,credit_fen FROM rent_payment WHERE bill_id=?",billId);
            if((input.expectedDepositCredit()!=null && input.expectedDepositCredit()!=(receipt.number("credit_fen")>0))
                    || input.expectedPaidFen()!=null && (input.expectedPaidFen()!=receipt.number("paid_fen")
                    || (receipt.number("amount_fen")>receipt.number("credit_fen") && !java.util.Objects.equals(input.couponId(),receipt.nullable("coupon_id")))))
                throw conflict("账单已支付，实付或优惠券与本次确认不同，请核对付款记录");
            return contracts.detail(contract.number("id"),actor);
        }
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
        long gross=bill.number("amount_fen"),balance=gross-credit,discount=0;
        Long coupon=input.couponId();
        if(coupon!=null){
            actor.require("TENANT");
            var ticket=db.one("SELECT * FROM user_coupon WHERE id=? AND tenant_user_id=? FOR UPDATE",
                    coupon,actor.userId());
            discount=CouponRules.quote(new CouponRules.Bill(contract.number("owner_user_id"),gross,credit,first,true),
                    ticket,Instant.now()).require();
        }
        long payable=balance-discount;
        if(input.expectedPaidFen()!=null && input.expectedPaidFen()!=payable)throw conflict("实付金额已变化，请重新核对后确认");
        if(discount>0 && db.update("UPDATE user_coupon SET used_at=CURRENT_TIMESTAMP(3) WHERE id=? AND used_at IS NULL AND use_until>CURRENT_TIMESTAMP(3)",coupon)!=1)
            throw conflict("所选优惠券已失效，请重新核对");
        if(discount>0)drill.checkpoint("after-redeem");
        if(credit>0){
            deposits.dispose(contract.number("booking_id"),"RENT_CREDIT","线上合同首期租金抵扣预约款");
            depositTransaction=db.one("SELECT id FROM deposit_transaction WHERE booking_id=? AND kind='RENT_CREDIT'",contract.number("booking_id")).number("id");
        }
        long paymentId=db.insert("INSERT INTO rent_payment(bill_id,tenant_user_id,owner_user_id,request_id,amount_fen,credit_fen,paid_fen,deposit_transaction_id,coupon_id,coupon_discount_fen) VALUES(?,?,?,?,?,?,?,?,?,?)",billId,actor.userId(),contract.number("owner_user_id"),input.requestId().toString(),gross,credit,payable,depositTransaction,discount==0?null:coupon,discount);
        db.update("UPDATE rent_bill SET status='PAID',paid_at=CURRENT_TIMESTAMP(3) WHERE id=?",billId);
        entries.rent(paymentId);
        if(first)leases.activateFromContract(contract.number("intent_id"));
        promotion.event(actor,"RENT_BILL",billId,"SIMULATED_PAY","本期租金已模拟支付，金额和预约款抵扣由服务器确定");return contracts.detail(contract.number("id"),actor);
    }

    /** 到期未付账单只通知一次，不自动扣款、不自动判责或加收费用。 */
    public void remind(long billId){
        var initial=db.one("SELECT contract_id FROM rent_bill WHERE id=?",billId);if(initial==null)return;
        var contract=contracts.lock(initial.number("contract_id"));var bill=db.one("SELECT * FROM rent_bill WHERE id=? FOR UPDATE",billId);
        if(!java.util.Set.of("ACTIVE","ENDED").contains(contract.text("status")) || !bill.text("status").equals("PENDING") || bill.time("notified_at")!=null || !expired(bill.time("due_at"),Instant.now()))return;
        db.update("UPDATE rent_bill SET notified_at=CURRENT_TIMESTAMP(3) WHERE id=?",billId);promotion.systemEvent("RENT_BILL",billId,"DUE","租金账单已到付款日期，请租客主动支付");
    }

    /** 租期自然结束后释放出租单元，保留未付账单和历史付款供后续处理。 */
    public void endDue(long contractId){
        var contract=contracts.lock(contractId);
        if(!contract.text("status").equals("ACTIVE") || LocalDate.parse(contract.text("end_date")).isAfter(LocalDate.now(ContractService.RENT_ZONE)))return;
        db.update("UPDATE lease_contract SET status='ENDED',version=version+1 WHERE id=?",contractId);
        db.update("UPDATE lease_intent SET status='ENDED',version=version+1 WHERE id=? AND status='ACTIVE'",contract.number("intent_id"));
        promotion.finishIntent(contract.number("intent_id"));
        promotion.systemEvent("CONTRACT",contractId,"END_DUE","合同租期已结束，出租单元已释放，历史账单保留");
    }
}
