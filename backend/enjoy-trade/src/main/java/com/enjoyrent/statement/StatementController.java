package com.enjoyrent.statement;

import com.enjoyrent.common.api.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;
import static com.enjoyrent.common.business.BusinessRules.*;

@RestController
@RequiredArgsConstructor
public class StatementController {
    private final BusinessStore db;
    private final PersonalEntries entries;
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");

    private static final String LINE="""
        SELECT personal_entry.*, CASE WHEN origin='WALLET' THEN 'WALLET'
            WHEN EXISTS(SELECT 1 FROM booking b WHERE b.id=personal_entry.booking_id
                AND b.owner_user_id=personal_entry.user_id) THEN 'OWNER' ELSE 'TENANT' END perspective
        """;
    public record Line(long id,String name,String perspective,String origin,String kind,String reference,String original,
                       long refId,Instant at,long amountFen,long availableDelta,long frozenDelta,String status,
                       Long bookingId,Long contractId,Long billId,Long grossFen,long creditFen,long discountFen,Long couponId){}
    public record Statement(List<Line> items,int page,int size,long total,long incomeFen,long expenseFen,
                            long netFen,boolean walletReady){}

    @GetMapping("/api/me/transactions")
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ApiResponse<Statement> list(Authentication auth,@RequestParam(defaultValue="1")int page,
            @RequestParam(defaultValue="15")int size,@RequestParam(required=false)LocalDate from,
            @RequestParam(required=false)LocalDate to,@RequestParam(defaultValue="ALL")String origin,
            @RequestParam(defaultValue="ALL")String direction,@RequestParam(required=false)String month){
        PageResult.validate(page,size);
        if(month!=null && !month.isBlank()){
            if(from!=null || to!=null)throw bad("月份和区间只能选择一种");
            try{
                var period=YearMonth.parse(month);
                from=period.atDay(1);
                to=period.atEndOfMonth();
            }catch(DateTimeException e){throw bad("请选择正确的月份");}
        }
        if(from!=null && to!=null && to.isBefore(from) || from!=null && from.getYear()<1970 || to!=null && to.getYear()>9998)
            throw bad("请核对起止日期");
        long who=BusinessActor.from(auth).userId();
        String filter=" FROM personal_entry WHERE user_id=?";
        var args=new ArrayList<Object>();
        args.add(who);
        if(from!=null){filter+=" AND happened_at>=?";args.add(Timestamp.from(from.atStartOfDay(ZONE).toInstant()));}
        if(to!=null){filter+=" AND happened_at<?";args.add(Timestamp.from(to.plusDays(1).atStartOfDay(ZONE).toInstant()));}
        if(!"ALL".equals(origin)){
            if(!Set.of("DEPOSIT","RENT","WALLET").contains(origin))throw bad("未知资金类型");
            filter+=" AND origin=?";args.add(origin);
        }
        filter+=switch(direction){
            case "ALL"->"";
            case "IN"->" AND amount_fen>0";
            case "OUT"->" AND amount_fen<0";
            case "NEUTRAL"->" AND amount_fen=0";
            default->throw bad("未知收支方向");
        };
        var total=db.one("""
            SELECT COUNT(*) n,COALESCE(SUM(GREATEST(amount_fen,0)),0) income,
                COALESCE(SUM(GREATEST(-amount_fen,0)),0) expense
            """+filter,args.toArray());
        long income=total.number("income"),expense=total.number("expense");
        args.add(size);args.add((long)(page-1)*size);
        var rows=db.list(LINE+filter+" ORDER BY happened_at DESC,id DESC LIMIT ? OFFSET ?",args.toArray());
        return ApiResponse.success(new Statement(rows.stream().map(this::view).toList(),page,size,total.number("n"),
                income,expense,income-expense,db.count("SELECT COUNT(*) FROM wallet_backfill WHERE complete")>0));
    }

    @GetMapping("/api/me/transactions/{id}")
    public ApiResponse<Line> detail(Authentication auth,@PathVariable long id){
        var line=db.one(LINE+" FROM personal_entry WHERE user_id=? AND id=?",BusinessActor.from(auth).userId(),id);
        if(line==null)throw missing();
        return ApiResponse.success(view(line));
    }
    @PostMapping("/api/admin/transactions/replay")
    public ApiResponse<Void> rebuild(Authentication auth){
        BusinessActor.from(auth).require("ADMIN");
        entries.replay();
        return ApiResponse.success();
    }

    private Line view(Row r){
        long delta=r.number("amount_fen");
        String title=switch(r.text("kind")){
            case "PAY" -> "支付预约款";
            case "REFUND" -> "退回预约款";
            case "RENT_CREDIT" -> delta==0?"预约款抵租":"收到抵租预约款";
            case "COMPENSATE" -> delta==0?"预约款转作补偿":"收到预约补偿";
            case "RENT_PAYMENT" -> delta>0?"收到租金":delta<0?"支付租金":"本期租金已抵清";
            case "SIMULATED_TOP_UP" -> "推广钱包充值";
            case "RESERVE" -> "推广预算冻结";
            case "RELEASE" -> "推广预算释放";
            case "REWARD_NET" -> delta>0?"收到推广奖励":"支付推广奖励";
            case "REWARD_FEE" -> "推广服务费";
            case "REVERSAL" -> "推广奖励冲正";
            default -> "资金变动";
        };
        return new Line(r.number("id"),title,r.text("perspective"),r.text("origin"),r.text("kind"),r.text("ref_key"),r.text("original_key"),
                r.number("ref_id"),r.time("happened_at"),delta,r.number("available_delta"),r.number("frozen_delta"),
                "POSTED",r.nullable("booking_id"),r.nullable("contract_id"),r.nullable("bill_id"),r.nullable("gross_fen"),
                r.number("credit_fen"),r.number("discount_fen"),r.nullable("coupon_id"));
    }
}
