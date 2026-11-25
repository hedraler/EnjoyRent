package com.enjoyrent.booking.service;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.model.FilePurpose;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.promotion.PromotionService;
import com.enjoyrent.promotion.PromotionContracts.Source;
import com.enjoyrent.wallet.dto.WalletContracts.Purpose;
import com.enjoyrent.wallet.service.WalletLedgerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import static com.enjoyrent.common.business.BusinessRules.*;

/** 租赁意向和成交业务服务，负责选择最新有效到场归属、完整成交预算、双方凭证及人工审核。24小时未提交则释放，审核和争议保留冻结；成交仅影响当前出租对象，不改变其他房间状态。 */
@Service @RequiredArgsConstructor
@Transactional(isolation=Isolation.READ_COMMITTED)
public class LeaseService {
    private final BusinessStore db;
    private final BookingService bookings;
    private final PromotionService promotion;
    private final WalletLedgerService wallet;
    private final DepositService deposit;
    private final FileReferenceValidator files;
    private final ObjectMapper json;

    /** 房东确认同租客同出租对象意向时，按创建时间及ID选择最新有效到场并固定来源。 */
    public Intent create(long bookingId,Action input,BusinessActor actor){
        Row original=bookings.locked(bookingId);bookings.owner(original,actor);bookings.version(original,input.version());
        // 已接受且核实到场的历史权益不因后来下架或合作撤销失效；占用由有效意向唯一约束保护。
        Row selected=db.one("SELECT * FROM booking WHERE tenant_user_id=? AND unit_id=? AND status='ARRIVED' ORDER BY created_at DESC,id DESC LIMIT 1 FOR UPDATE",original.number("tenant_user_id"),original.number("unit_id"));if(selected==null)throw conflict("没有同租客同出租对象的有效到场，跨对象须人工核查");
        Row existing=db.one("SELECT * FROM lease_intent WHERE unit_id=? AND status IN ('DRAFT','REVIEW','DISPUTED','ACTIVE')",original.number("unit_id"));if(existing!=null){if(existing.number("booking_id")==selected.number("id"))return view(existing,actor);throw conflict("出租对象已有有效意向或租赁");}
        Source source=bookings.source(selected);long id=db.insert("INSERT INTO lease_intent(booking_id,unit_id,tenant_user_id,owner_user_id,source_json,owner_evidence_json,tenant_evidence_json,deadline) VALUES(?,?,?,?,?,'[]','[]',?)",selected.number("id"),selected.number("unit_id"),selected.number("tenant_user_id"),selected.number("owner_user_id"),source==null?null:json.writeValueAsString(source),Timestamp.from(Instant.now().plus(Duration.ofHours(24))));
        Long hold=source!=null && source.dealFen()>0?wallet.reserve(selected.number("owner_user_id"),Purpose.DEAL_REWARD,"INTENT_"+id,source.dealFen()).id():null;
        db.update("UPDATE lease_intent SET deal_reservation_id=? WHERE id=?",hold,id);event(actor,id,"CREATE",input.reason());return view(row(id),actor);
    }

    /** 双方分别确认线下签约和首租支付，凭证齐备后才进入审核，客户端无法替另一方确认。 */
    public Intent confirm(long id,Confirm input,BusinessActor actor){
        Row intent=locked(id);participant(intent,actor);bookings.version(intent,input.version());if(!intent.text("status").equals("DRAFT") || expired(intent.time("deadline"),Instant.now()))throw conflict("意向已到期或正在审核");
        if(db.count("SELECT COUNT(*) FROM lease_contract WHERE intent_id=?",id)>0)throw conflict("线上合同请查看合同后签署，并在平台支付首期租金");
        if(!input.signed() || !input.firstRentPaid())throw bad("须确认已签约并支付线下首笔租金");
        for(Long file:input.evidenceFileIds())files.require(file,actor.userId(),FilePurpose.LEASE_EVIDENCE);
        boolean owner=actor.userId()==intent.number("owner_user_id");String evidence=json.writeValueAsString(input.evidenceFileIds());
        if(owner)db.update("UPDATE lease_intent SET owner_confirmed=TRUE,owner_evidence_json=?,version=version+1 WHERE id=?",evidence,id);
        else db.update("UPDATE lease_intent SET tenant_confirmed=TRUE,tenant_evidence_json=?,version=version+1 WHERE id=?",evidence,id);
        db.update("UPDATE lease_intent SET status='REVIEW' WHERE id=? AND owner_confirmed=TRUE AND tenant_confirmed=TRUE",id);event(actor,id,"CONFIRM","已确认签约及首笔租金，提交本人凭证");return view(row(id),actor);
    }

    /** 管理员审核双方凭证，批准时执行预约款抵租并创建独立完整成交奖励。 */
    public Intent review(long id,Decision input,BusinessActor actor){
        actor.require("ADMIN");Row intent=locked(id);independent(intent,actor);bookings.version(intent,input.version());if(!Set.of("REVIEW","DISPUTED").contains(intent.text("status")))throw conflict("意向不在审核或争议中");
        if(input.approve()){
            if(db.count("SELECT COUNT(*) FROM lease_contract WHERE intent_id=?",id)>0)throw conflict("线上合同由首期租金支付确认成交，不能人工标记付款成功");
            if(intent.number("owner_confirmed")==0 || intent.number("tenant_confirmed")==0)throw conflict("双方尚未全部确认");
            for(Long file:ids(intent.text("owner_evidence_json")))files.require(file,intent.number("owner_user_id"),FilePurpose.LEASE_EVIDENCE);
            for(Long file:ids(intent.text("tenant_evidence_json")))files.require(file,intent.number("tenant_user_id"),FilePurpose.LEASE_EVIDENCE);
            Row payment=db.one("SELECT status FROM booking_payment WHERE booking_id=?",intent.number("booking_id"));if(payment!=null && payment.text("status").equals("PAID"))deposit.dispose(intent.number("booking_id"),"RENT_CREDIT","成交确认，未退款预约款抵首租");
            Source source=bookings.source(intent);if(source!=null && source.dealFen()>0){long amount=source.dealFen();db.insert("INSERT INTO reward_claim(booking_id,intent_id,kind,owner_user_id,creator_user_id,reservation_id,gross_fen,fee_fen,net_fen,eligible_at) VALUES(?,?,'DEAL_REWARD',?,?,?,?,?,?,?)",intent.number("booking_id"),id,intent.number("owner_user_id"),source.creatorUserId(),intent.number("deal_reservation_id"),amount,fee(amount),amount-fee(amount),Timestamp.from(Instant.now().plus(Duration.ofHours(48))));}
        }else release(intent,"成交审核未通过");
        db.update("UPDATE lease_intent SET status=?,review_reason=?,version=version+1 WHERE id=?",input.approve()?"ACTIVE":"REJECTED",input.reason(),id);if(!input.approve())syncContract(id,"CANCELLED",true);event(actor,id,input.approve()?"APPROVE":"REJECT",input.reason());return view(row(id),actor);
    }

    /** 已签线上合同的首期付款在同一事务中确认成交，不能通过旧凭证接口绕过支付记录。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public void activateFromContract(long id){
        Row intent=locked(id);if(intent.text("status").equals("ACTIVE"))return;
        if(!intent.text("status").equals("DRAFT") || expired(intent.time("deadline"),Instant.now()))throw conflict("签约付款期限已过或意向状态已变化");
        Row contract=db.one("SELECT * FROM lease_contract WHERE intent_id=? FOR UPDATE",id);
        if(contract==null || !contract.text("status").equals("SIGNED") || contract.time("tenant_signed_at")==null
            || db.count("SELECT COUNT(*) FROM rent_bill b JOIN rent_payment p ON p.bill_id=b.id WHERE b.contract_id=? AND b.period_no=1 AND b.status='PAID'",contract.number("id"))!=1)throw conflict("合同尚未签署或首期租金尚未支付");
        Source source=bookings.source(intent);
        if(source!=null && source.dealFen()>0){long amount=source.dealFen();db.insert("INSERT INTO reward_claim(booking_id,intent_id,kind,owner_user_id,creator_user_id,reservation_id,gross_fen,fee_fen,net_fen,eligible_at) VALUES(?,?,'DEAL_REWARD',?,?,?,?,?,?,?)",intent.number("booking_id"),id,intent.number("owner_user_id"),source.creatorUserId(),intent.number("deal_reservation_id"),amount,fee(amount),amount-fee(amount),Timestamp.from(Instant.now().plus(Duration.ofHours(48))));}
        db.update("UPDATE lease_intent SET status='ACTIVE',version=version+1 WHERE id=?",id);
        db.update("UPDATE lease_contract SET status='ACTIVE',version=version+1 WHERE id=?",contract.number("id"));
        promotion.systemEvent("CONTRACT",contract.number("id"),"ACTIVATE","合同已签署且首期租金已支付，成交确认完成");
    }

    /** 待签约双方可取消意向，审核及争议中必须由管理员处理，已成立到场奖励不受影响。 */
    public Intent cancel(long id,Action input,BusinessActor actor){Row intent=locked(id);participant(intent,actor);bookings.version(intent,input.version());if(!intent.text("status").equals("DRAFT"))throw conflict("审核、争议或生效租赁须人工处理");release(intent,"双方取消待签约意向");db.update("UPDATE lease_intent SET status='CANCELLED',review_reason=?,version=version+1 WHERE id=?",input.reason(),id);syncContract(id,"CANCELLED",true);event(actor,id,"CANCEL",input.reason());return view(row(id),actor);}

    /** 参与方对未结算成交提出争议，审核和预算保持冻结，不自动追回已结算收益。 */
    public Intent dispute(long id,Action input,BusinessActor actor){Row intent=locked(id);participant(intent,actor);bookings.version(intent,input.version());if(!Set.of("DRAFT","REVIEW","ACTIVE").contains(intent.text("status")))throw conflict("当前意向无法提出争议");if(intent.text("status").equals("ACTIVE"))throw conflict("已成交的解约请提交运营申诉，不能重新审核或自动追回奖励");db.update("UPDATE lease_intent SET status='DISPUTED',review_reason=?,version=version+1 WHERE id=?",input.reason(),id);syncContract(id,"DISPUTED",false);event(actor,id,"DISPUTE",input.reason());return view(row(id),actor);}

    /** 24小时仍未进入审核的意向关闭并释放成交预算，审核和争议不被定时任务释放。 */
    public void expire(long id){Row intent=locked(id);if(intent.text("status").equals("DRAFT") && expired(intent.time("deadline"),Instant.now())){release(intent,"24小时未完成签约确认及首期付款");db.update("UPDATE lease_intent SET status='EXPIRED',version=version+1 WHERE id=?",id);syncContract(id,"EXPIRED",true);}}

    /** 管理员登记已成交租赁解除，停止占用当前房间，历史奖励和流水不自动更改。 */
    public Intent end(long id,Action input,BusinessActor actor){actor.require("ADMIN");Row intent=locked(id);independent(intent,actor);bookings.version(intent,input.version());if(!intent.text("status").equals("ACTIVE"))throw conflict("租赁尚未生效或已经结束");db.update("UPDATE lease_intent SET status='ENDED',review_reason=?,version=version+1 WHERE id=?",input.reason(),id);syncContract(id,"ENDED",false);event(actor,id,"END_MANUALLY",input.reason());return view(row(id),actor);}

    /** 合同沿用意向的占用和退出规则，关闭前期流程时一并取消尚未支付的账单。 */
    private void syncContract(long intentId,String status,boolean closeBills){
        db.update("UPDATE lease_contract SET status=?,version=version+1 WHERE intent_id=?",status,intentId);
        if(closeBills)db.update("UPDATE rent_bill SET status='CANCELLED' WHERE status='PENDING' AND contract_id IN (SELECT id FROM lease_contract WHERE intent_id=?)",intentId);
        if(status.equals("ENDED"))db.update("UPDATE rent_bill SET status='CANCELLED' WHERE status='PENDING' AND due_at>UTC_TIMESTAMP(3) AND contract_id IN (SELECT id FROM lease_contract WHERE intent_id=?)",intentId);
    }

    /** 本人或管理员查看意向，其他参与者看不到对方的私有凭证ID。 */
    @Transactional(readOnly=true)
    public Intent detail(long id,BusinessActor actor){Row intent=row(id);if(!actor.roles().contains("ROLE_ADMIN"))participant(intent,actor);return view(intent,actor);}

    /** 分页读取本人参与意向，管理员可读取全队列。 */
    @Transactional(readOnly=true)
    public PageResult<Intent> list(BusinessActor actor,int page,int size){PageResult.validate(page,size);boolean admin=actor.roles().contains("ROLE_ADMIN");String filter=admin?" FROM lease_intent":" FROM lease_intent WHERE owner_user_id=? OR tenant_user_id=?";Object[] params=admin?new Object[]{}:new Object[]{actor.userId(),actor.userId()};var args=new ArrayList<>(Arrays.asList(params));args.add(size);args.add((page-1)*size);return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(r->view(r,actor)).toList(),page,size,db.count("SELECT COUNT(*)"+filter,params));}

    /** 用户端只分页读取本人指定身份的业务，不沿用管理员的全局队列视角。 */
    @Transactional(readOnly=true)
    public PageResult<Intent> personalList(BusinessActor actor,String perspective,int page,int size){PageResult.validate(page,size);String column=switch(perspective){case "tenant"->"tenant_user_id";case "owner"->"owner_user_id";default->throw bad("业务视角不合法");};if(perspective.equals("owner"))actor.require("OWNER");if(perspective.equals("creator"))actor.require("CREATOR");String filter=" FROM lease_intent WHERE "+column+"=?";Object[] params=new Object[]{actor.userId()};var args=new ArrayList<>(Arrays.asList(params));args.add(size);args.add((page-1)*size);return new PageResult<>(db.list("SELECT *"+filter+" ORDER BY id DESC LIMIT ? OFFSET ?",args.toArray()).stream().map(r->view(r,actor)).toList(),page,size,db.count("SELECT COUNT(*)"+filter,params));}

    /** 固定房源、预约、意向的锁顺序，避免与付款及退款产生相反锁序。 */
    private Row locked(long id){Row intent=row(id);bookings.locked(intent.number("booking_id"));return db.one("SELECT * FROM lease_intent WHERE id=? FOR UPDATE",id);}
    /** 读取内部意向记录。 */
    private Row row(long id){Row result=db.one("SELECT * FROM lease_intent WHERE id=?",id);if(result==null)throw missing();return result;}
    /** 校验意向双方身份。 */
    private void participant(Row intent,BusinessActor actor){if(actor.userId()!=intent.number("owner_user_id") && actor.userId()!=intent.number("tenant_user_id"))throw missing();}
    /** 拒绝房东、租客或受益创作者审核自己参与的成交。 */
    private void independent(Row intent,BusinessActor actor){Source source=bookings.source(intent);if(actor.userId()==intent.number("owner_user_id") || actor.userId()==intent.number("tenant_user_id") || (source!=null && actor.userId()==source.creatorUserId()))throw forbidden();}
    /** 全额释放意向专用成交预留。 */
    private void release(Row intent,String reason){if(intent.nullable("deal_reservation_id")!=null)wallet.release(intent.number("owner_user_id"),intent.number("deal_reservation_id"),reason);}
    /** 解析固定格式的文件ID数组。 */
    private List<Long> ids(String value){List<Long> result=new ArrayList<>();for(var node:json.readTree(value))result.add(node.asLong());return result;}
    /** 输出按访问者裁剪的意向响应，完整合作快照保持只读。 */
    private Intent view(Row row,BusinessActor actor){Row contract=db.one("SELECT id FROM lease_contract WHERE intent_id=?",row.number("id"));boolean admin=actor.roles().contains("ROLE_ADMIN");return new Intent(row.number("id"),row.number("booking_id"),row.number("unit_id"),row.number("tenant_user_id"),row.number("owner_user_id"),row.text("status"),row.number("version"),row.time("deadline"),row.number("owner_confirmed")!=0,row.number("tenant_confirmed")!=0,admin || actor.userId()==row.number("owner_user_id")?ids(row.text("owner_evidence_json")):List.of(),admin || actor.userId()==row.number("tenant_user_id")?ids(row.text("tenant_evidence_json")):List.of(),bookings.source(row),row.text("review_reason"),contract==null?null:contract.number("id"));}
    /** 保存与意向状态共同提交的人工操作记录。 */
    private void event(BusinessActor actor,long id,String action,String reason){promotion.event(actor,"INTENT",id,action,reason);}
}
