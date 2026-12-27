package com.enjoyrent.wallet.service;

import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.mapper.*;
import com.enjoyrent.wallet.model.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** 推广资金的记账核心，负责模拟入账、奖励预留与释放，保证余额投影和相抵分录共同提交。所有写入必须加入调用方事务，以便后续预约状态与资金操作保持原子性，不提供任意改余额的HTTP入口。 */
@Service @RequiredArgsConstructor
public class WalletLedgerService {
    public static final long MAX_BALANCE_FEN=1_000_000_000_000L;
    private final WalletAccountMapper accounts;
    private final com.enjoyrent.infrastructure.messaging.DomainOutbox events;
    private final WalletLedgerMapper ledger;
    private final WalletReservationMapper reservations;

    /** 在演示业务事务中按服务器决定的金额入账，同一操作键重复调用返回首次记账结果。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public Transaction simulatedTopUp(long userId,String packageCode,long amount,UUID requestId) {
        requireAmount(amount);
        if(requestId==null || packageCode==null || !packageCode.matches("SMALL|MEDIUM|LARGE")) throw bad("充值请求不合法");
        // 当前充值路径固定先系统后用户；预留和释放只锁一个用户账户。
        WalletAccount clearing=accounts.lockClearing();
        if(clearing==null) throw new IllegalStateException("模拟对手账户尚未初始化");
        WalletAccount user=lockUser(userId,true);
        String key="TOPUP:"+userId+":"+requestId;
        String hash=hash("TOPUP|"+userId+"|"+packageCode+"|"+amount);
        WalletTransaction prior=ledger.byOperation(key);
        if(prior!=null) return repeated(prior,hash);
        long available=add(user.getAvailableFen(),amount),clearingBalance=add(clearing.getAvailableFen(),-amount);
        userBalance(available,user.getFrozenFen());
        WalletTransaction transaction=transaction(user,key,hash,"SIMULATED_TOP_UP","DEMO_TOP_UP",requestId.toString(),amount,available,user.getFrozenFen(),"模拟充值");
        post(transaction,List.of(entry(clearing,"AVAILABLE",-amount,clearingBalance),entry(user,"AVAILABLE",amount,available)));
        update(clearing,clearingBalance,0);update(user,available,user.getFrozenFen());
        return result(transaction.getId());
    }

    /** 为指定到场或成交业务预留推广资金，同业务和金额重复调用不再次冻结，已释放业务不可重新预留。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public Reservation reserve(long userId,Purpose purpose,String businessKey,long amount) {
        requireAmount(amount);requireBusiness(purpose,businessKey);
        WalletAccount account=lockUser(userId,true);
        WalletReservation prior=reservations.byBusiness(account.getId(),purpose.name(),businessKey);
        if(prior!=null){
            if(prior.getAmountFen()!=amount) throw conflict("同一业务预留金额不一致");
            if(!"RESERVED".equals(prior.getStatus())) throw conflict("该业务预留已释放，不能再次冻结");
            return WalletViews.reservation(prior);
        }
        if(account.getAvailableFen()<amount) throw conflict("推广资金可用余额不足");
        long available=account.getAvailableFen()-amount,frozen=add(account.getFrozenFen(),amount);
        userBalance(available,frozen);
        String key="RESERVE:"+account.getId()+":"+purpose+":"+businessKey;
        WalletTransaction transaction=transaction(account,key,hash(key+"|"+amount),"RESERVE",purpose.name(),businessKey,amount,available,frozen,"预留推广奖励资金");
        post(transaction,List.of(entry(account,"AVAILABLE",-amount,available),entry(account,"FROZEN",amount,frozen)));
        update(account,available,frozen);
        WalletReservation reservation=new WalletReservation();reservation.setAccountId(account.getId());reservation.setPurpose(purpose.name());
        reservation.setBusinessKey(businessKey);reservation.setAmountFen(amount);reservation.setReserveTransactionId(transaction.getId());
        if(reservations.insert(reservation)!=1) throw new IllegalStateException("预留关系保存失败");
        return WalletViews.reservation(reservations.lock(reservation.getId(),account.getId()));
    }

    /** 全额释放本人业务预留，重复释放返回原结果；释放金额只从服务端原始记录取得，允许停用账号解除业务冻结。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public Reservation release(long userId,long reservationId,String reason) {
        if(reason==null || reason.isBlank() || reason.length()>200) throw bad("请提供合法释放原因");
        WalletAccount account=lockUser(userId,false);
        WalletReservation reservation=reservations.lock(reservationId,account.getId());
        if(reservation==null) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"预留不存在或不属于该账户");
        if("RELEASED".equals(reservation.getStatus())) return WalletViews.reservation(reservation);
        if(!"RESERVED".equals(reservation.getStatus()))throw conflict("该预留已经结算，不能释放");
        long amount=reservation.getAmountFen();
        if(account.getFrozenFen()<amount) throw new IllegalStateException("冻结余额与业务预留不一致");
        long available=add(account.getAvailableFen(),amount),frozen=account.getFrozenFen()-amount;
        userBalance(available,frozen);
        String key="RELEASE:"+reservationId;
        WalletTransaction transaction=transaction(account,key,hash(key+"|"+amount),"RELEASE",reservation.getPurpose(),reservation.getBusinessKey(),amount,available,frozen,reason.trim());
        post(transaction,List.of(entry(account,"FROZEN",-amount,frozen),entry(account,"AVAILABLE",amount,available)));
        update(account,available,frozen);
        if(reservations.release(reservationId,transaction.getId())!=1) throw conflict("预留状态已变化");
        return WalletViews.reservation(reservations.lock(reservationId,account.getId()));
    }

    /** 在奖励业务事务内将完整预留拆为创作者实得和平台费，统一锁顺序并保留两条相抵分录。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public void settle(long ownerId,long creatorId,long reservationId,long gross,long fee,String key){
        requireAmount(gross);if(ownerId==creatorId || fee<0 || fee>gross || key==null || !key.matches("[A-Za-z0-9_-]{1,80}"))throw bad("结算参数不合法");
        WalletAccount platform=accounts.lockPlatform();if(platform==null)throw new IllegalStateException("平台费用账户未安装");
        Map<Long,WalletAccount> users=new HashMap<>();for(long userId:new TreeSet<>(List.of(ownerId,creatorId)))users.put(userId,lockUser(userId,true));
        WalletAccount owner=users.get(ownerId),creator=users.get(creatorId);WalletReservation hold=reservations.lock(reservationId,owner.getId());
        if(hold==null || hold.getAmountFen()!=gross)throw conflict("奖励预留不一致");
        if("SETTLED".equals(hold.getStatus())){if(!key.equals(hold.getSettlementKey()))throw conflict("预留已经用于其他结算");return;}
        if(!"RESERVED".equals(hold.getStatus()) || owner.getFrozenFen()<gross)throw conflict("奖励预留不可结算");
        long net=gross-fee;userBalance(add(creator.getAvailableFen(),net),creator.getFrozenFen());
        if(net>0)rewardLeg(owner,creator,"AVAILABLE",net,"REWARD_NET",key+"_NET",hold.getPurpose());
        if(fee>0)rewardLeg(owner,platform,"AVAILABLE",fee,"REWARD_FEE",key+"_FEE",hold.getPurpose());
        if(reservations.settle(reservationId,key)!=1)throw conflict("预留状态已变化");
    }

    /** 将一部分冻结资金划给单一接收账户，两个分录与双方投影共同提交。 */
    private void rewardLeg(WalletAccount owner,WalletAccount target,String bucket,long amount,String kind,String key,String purpose){
        long frozen=owner.getFrozenFen()-amount,received=add(target.getAvailableFen(),amount);
        WalletTransaction transaction=transaction(owner,key,hash(key+"|"+amount),kind,purpose,key,amount,owner.getAvailableFen(),frozen,"模拟奖励结算");
        post(transaction,List.of(entry(owner,"FROZEN",-amount,frozen),entry(target,bucket,amount,received)));
        update(owner,owner.getAvailableFen(),frozen);owner.setVersion(owner.getVersion()+1);
        update(target,received,target.getFrozenFen());target.setVersion(target.getVersion()+1);
    }

    /** 经独立人工核查后以新增流水冲正完整奖励，不修改原结算，接收方余额不足时整笔拒绝。 */
    @Transactional(propagation=Propagation.MANDATORY)
    public void reverseReward(long ownerId,long creatorId,long gross,long fee,String key){
        requireAmount(gross);if(ownerId==creatorId || fee<0 || fee>gross || key==null || !key.matches("[A-Za-z0-9_-]{1,80}"))throw bad("冲正参数不合法");
        WalletAccount platform=accounts.lockPlatform();if(platform==null)throw new IllegalStateException("平台账户未安装");
        Map<Long,WalletAccount> users=new HashMap<>();for(long id:new TreeSet<>(List.of(ownerId,creatorId)))users.put(id,lockUser(id,false));
        WalletAccount owner=users.get(ownerId),creator=users.get(creatorId);long net=gross-fee;
        userBalance(add(owner.getAvailableFen(),gross),owner.getFrozenFen());
        if(creator.getAvailableFen()<net || platform.getAvailableFen()<fee)throw conflict("受益方余额不足，须继续人工处理，不能制造负余额");
        if(net>0)reverseLeg(creator,owner,net,key+"_NET");if(fee>0)reverseLeg(platform,owner,fee,key+"_FEE");
    }

    /** 新增一对相抵冲正分录并更新双方可用投影，原始结算分录保持不变。 */
    private void reverseLeg(WalletAccount from,WalletAccount owner,long amount,String key){
        long available=add(owner.getAvailableFen(),amount),remaining=from.getAvailableFen()-amount;
        WalletTransaction transaction=transaction(owner,key,hash(key+"|"+amount),"REVERSAL","REWARD_REVERSAL",key,amount,available,owner.getFrozenFen(),"人工核查奖励冲正");
        post(transaction,List.of(entry(from,"AVAILABLE",-amount,remaining),entry(owner,"AVAILABLE",amount,available)));
        update(from,remaining,from.getFrozenFen());from.setVersion(from.getVersion()+1);update(owner,available,owner.getFrozenFen());owner.setVersion(owner.getVersion()+1);
    }

    /** 检查用户资格并创建或锁定零起点账户，释放路径不会新建不存在的账户。 */
    private WalletAccount lockUser(long userId,boolean create) {
        if(userId<=0 || (create && accounts.userEnabled(userId)!=1)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"账号不可用于新增资金业务");
        if(create)accounts.ensureUser(userId);
        WalletAccount account=accounts.lockUser(userId);
        if(account==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"资金账户不存在");
        return account;
    }

    /** 生成一条余额桶分录，交易ID与顺序在统一过账时填写。 */
    private WalletEntry entry(WalletAccount account,String bucket,long delta,long after) {
        WalletEntry entry=new WalletEntry();entry.setAccountId(account.getId());entry.setBucket(bucket);entry.setDeltaFen(delta);entry.setBalanceAfter(after);return entry;
    }

    /** 创建包含稳定业务快照的流水，避免幂等重试时返回后续变动后的余额。 */
    private WalletTransaction transaction(WalletAccount account,String key,String hash,String kind,String businessType,String businessKey,long amount,long available,long frozen,String note) {
        WalletTransaction transaction=new WalletTransaction();transaction.setAccountId(account.getId());transaction.setOperationKey(key);transaction.setRequestHash(hash);
        transaction.setKind(kind);transaction.setBusinessType(businessType);transaction.setBusinessKey(businessKey);transaction.setAmountFen(amount);
        transaction.setAvailableAfter(available);transaction.setFrozenAfter(frozen);transaction.setNote(note);return transaction;
    }

    /** 验证两条分录金额守恒后新增流水与分录，任何写入失败都交由外层事务整体回滚。 */
    private void post(WalletTransaction transaction,List<WalletEntry> entries) {
        if(entries.size()!=2 || add(entries.get(0).getDeltaFen(),entries.get(1).getDeltaFen())!=0) throw new IllegalStateException("资金分录不平衡");
        if(ledger.insertTransaction(transaction)!=1 || transaction.getId()==null) throw new IllegalStateException("资金流水保存失败");
        // 共用主题只携带流水号，收款人和金额由受限读接口分发。
        events.change("WalletPosted","WALLET",transaction.getId(),1,Map.of("id",transaction.getId()));
        for(int index=0;index<entries.size();index++){
            WalletEntry entry=entries.get(index);entry.setTransactionId(transaction.getId());entry.setEntryNumber(index+1);
            if(entry.getDeltaFen()==0 || ledger.insertEntry(entry)!=1) throw new IllegalStateException("资金分录保存失败");
        }
    }

    /** 在行锁和版本约束下保存余额投影，拒绝未确认成功的写入。 */
    private void update(WalletAccount account,long available,long frozen) {
        account.setAvailableFen(available);account.setFrozenFen(frozen);
        if(accounts.update(account)!=1)throw conflict("账户已变化，请重试原请求");
    }

    /** 重复幂等键必须保持原始业务参数，不能换套餐或金额复用请求。 */
    private Transaction repeated(WalletTransaction prior,String requestHash) {
        if(!prior.getRequestHash().equals(requestHash))throw conflict("同一请求标识不能用于不同充值套餐");
        return result(prior.getId());
    }

    /** 用当前读组装已新增或刚刚等待到的幂等结果，避免外层旧快照隐藏分录。 */
    private Transaction result(long id) {
        WalletTransaction transaction=ledger.current(id);
        return WalletViews.transaction(transaction,ledger.currentEntries(id,transaction.getAccountId()));
    }

    /** 限制用户余额非负及总规模，避免整数溢出和异常资金投影。 */
    private void userBalance(long available,long frozen) {
        if(available<0 || frozen<0 || add(available,frozen)>MAX_BALANCE_FEN)throw conflict("账户余额超出允许范围");
    }

    /** 校验后端业务指定的预留金额，客户端不能直接调用预留接口。 */
    private void requireAmount(long amount) { if(amount<=0 || amount>MAX_BALANCE_FEN)throw bad("资金金额不合法"); }

    /** 约束业务标识格式，防止幂等键歧义或无界内容进入账本。 */
    private void requireBusiness(Purpose purpose,String key) {
        if(purpose==null || key==null || !key.matches("[A-Za-z0-9_-]{1,96}"))throw bad("资金业务标识不合法");
    }

    /** 精确执行整数加法，溢出时拒绝整笔业务而不截断金额。 */
    private long add(long left,long right) {
        try{return Math.addExact(left,right);}catch(ArithmeticException exception){throw conflict("资金金额超出允许范围");}
    }

    /** 计算规范化业务参数摘要，用于幂等参数比对而不是身份认证。 */
    private String hash(String input) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));}
        catch(NoSuchAlgorithmException exception){throw new IllegalStateException("SHA-256不可用",exception);}
    }

    /** 创建业务冲突响应，保持资金不足和重复请求语义清晰。 */
    private ResponseStatusException conflict(String message){return new ResponseStatusException(HttpStatus.CONFLICT,message);}

    /** 创建固定的请求参数错误。 */
    private ResponseStatusException bad(String message){return new ResponseStatusException(HttpStatus.BAD_REQUEST,message);}
}
