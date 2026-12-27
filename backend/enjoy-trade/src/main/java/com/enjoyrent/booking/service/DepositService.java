package com.enjoyrent.booking.service;

import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.booking.model.DepositMovementType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 50元预约款的独立记账服务。每次支付、退款、抵租或补偿保存一条不可变资金流向记录，必须加入持有预约行锁的业务事务，与推广钱包分账。 */
@Service @RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class DepositService {
    public static final String PLATFORM_ESCROW = "PLATFORM_ESCROW";
    public static final long AMOUNT_FEN = 5000;
    private final BusinessStore db;
    private final com.enjoyrent.statement.PersonalEntries entries;
    /** 为已接受预约幂等模拟支付5000分，金额和付款对象均来自服务器。 */
    public void pay(long bookingId){
        if(db.one("SELECT booking_id FROM booking_payment WHERE booking_id=?",bookingId)!=null)return;
        db.update("INSERT INTO booking_payment(booking_id,status) VALUES(?,'PAID')",bookingId);
        post(bookingId,DepositMovementType.PAY,"模拟支付50元预约款");
    }
    /** 将尚在托管的预约款全额处理为唯一去向，重复同去向安全返回，其他去向冲突。 */
    public boolean dispose(long bookingId,String status,String reason){
        var payment=db.one("SELECT * FROM booking_payment WHERE booking_id=? FOR UPDATE",bookingId);if(payment==null)return false;
        if(payment.text("status").equals(status))return false;if(!payment.text("status").equals("PAID"))throw conflict("预约款已退款、抵租或补偿，不能重复处理");
        DepositMovementType kind=switch(status){case "REFUNDED"->DepositMovementType.REFUND;case "RENT_CREDIT"->DepositMovementType.RENT_CREDIT;case "COMPENSATED"->DepositMovementType.COMPENSATE;default->throw bad("预约款去向不合法");};
        post(bookingId,kind,reason);
        if(db.update("UPDATE booking_payment SET status=?,disposed_at=CURRENT_TIMESTAMP(3) WHERE booking_id=? AND status='PAID'",status,bookingId)!=1)throw conflict("预约款状态已变化");
        return true;
    }
    /** 根据已锁定预约的真实参与者生成资金方向，不接受客户端提供科目或用户ID。 */
    private void post(long bookingId,DepositMovementType kind,String reason){
        var booking=db.one("SELECT tenant_user_id,owner_user_id FROM booking WHERE id=?",bookingId);
        if(booking==null)throw missing();
        String tenant=Long.toString(booking.number("tenant_user_id"));
        String owner=Long.toString(booking.number("owner_user_id"));
        String from=kind==DepositMovementType.PAY?tenant:PLATFORM_ESCROW;
        String to=switch(kind){case PAY->PLATFORM_ESCROW;case REFUND->tenant;case RENT_CREDIT,COMPENSATE->owner;};
        long id=db.insert("INSERT INTO deposit_transaction(booking_id,kind,operation_key,amount_fen,reason) VALUES(?,?,?,?,?)",bookingId,kind.name(),"DEPOSIT:"+bookingId+":"+kind.name(),AMOUNT_FEN,reason);
        db.update("INSERT INTO deposit_entry(transaction_id,from_id,to_id,kind,amount_fen) VALUES(?,?,?,?,?)",id,from,to,kind.name(),AMOUNT_FEN);
        entries.deposit(id);
    }
}
