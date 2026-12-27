package com.enjoyrent.wallet.service;

import com.enjoyrent.common.api.PageResult;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.mapper.*;
import com.enjoyrent.wallet.model.WalletEntry;
import com.enjoyrent.wallet.model.WalletTransaction;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.UUID;

/** 推广资金只读查询服务，提供本人余额、业务流水、预留分页及管理员一致性核对。在可重复读快照内组合投影与分录，防止并发记账产生虚假的核对差异。 */
@Service @RequiredArgsConstructor
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class WalletQueryService {
    private final WalletAccountMapper accounts;
    private final WalletLedgerMapper ledger;
    private final WalletReservationMapper reservations;

    /** 查询当前用户推广资金，不因浏览页面新建账户。 */
    public Summary summary(BusinessActor actor) { return WalletViews.summary(accounts.findUser(actor.userId())); }

    /** 工作台只查询一行。沿用账户不存在时的语义，数据库异常必须向上抛出。 */
    @Transactional(propagation=Propagation.SUPPORTS,readOnly=true)
    public Summary workspaceSummary(BusinessActor actor) {
        actor.require("OWNER");
        return WalletViews.summary(accounts.findUser(actor.userId()));
    }

    /** 查询本人同一次模拟充值的已提交结果，未查到不代表仍在执行的请求必然失败。 */
    public Transaction topUp(UUID requestId,BusinessActor actor) {
        var account=accounts.findUser(actor.userId());
        var transaction=account==null?null:ledger.topUp(account.getId(),requestId.toString());
        if(transaction==null)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"暂未查到本次充值记录，请稍后查询或重试原请求");
        return WalletViews.transaction(transaction,ledger.entries(transaction.getId(),account.getId()));
    }

    /** 分页读取本人业务流水及本人分录，不返回系统对手账户。 */
    public PageResult<Transaction> transactions(BusinessActor actor,int page,int size) {
        return transactionsFor(actor.userId(),page,size);
    }

    /** 校验管理员权限及目标用户是否存在，分页查询该用户的业务流水和账户分录。 */
    public PageResult<Transaction> auditTransactions(long userId,BusinessActor actor,int page,int size) {
        actor.require("ADMIN");
        if(accounts.userExists(userId)!=1)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"账号不存在");
        return transactionsFor(userId,page,size);
    }

    /** 校验分页参数后按用户查找钱包并查询流水，尚未开通钱包时返回空页。 */
    private PageResult<Transaction> transactionsFor(long userId,int page,int size) {
        PageResult.validate(page,size);var account=accounts.findUser(userId);
        if(account==null)return new PageResult<>(List.of(),page,size,0);
        return new PageResult<>(transactionsWithEntries(account.getId(),ledger.list(account.getId(),size,(page-1)*size)),
                page,size,ledger.count(account.getId()));
    }

    /** 批量读取当前页内属于指定账户的分录，按流水编号分组后按原页顺序组装结果。 */
    private List<Transaction> transactionsWithEntries(long accountId,List<WalletTransaction> rows) {
        if (rows.isEmpty()) return List.of();
        var entries = ledger.pageEntries(accountId, rows.stream().map(WalletTransaction::getId).toList())
                .stream().collect(java.util.stream.Collectors.groupingBy(WalletEntry::getTransactionId));
        return rows.stream().map(row -> WalletViews.transaction(row,entries.getOrDefault(row.getId(),List.of()))).toList();
    }

    /** 按本人流水号、关联业务或备注搜索，不改变全账户余额。 */
    public PageResult<Transaction> searchTransactions(BusinessActor actor,String keyword,int page,int size) {
        PageResult.validate(page,size);
        if(keyword.length()>100)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"搜索词最多100字");
        if(keyword.isBlank())return transactions(actor,page,size);
        var account=accounts.findUser(actor.userId());
        if(account==null)return new PageResult<>(List.of(),page,size,0);
        String query=keyword.trim();
        return new PageResult<>(transactionsWithEntries(account.getId(),ledger.search(account.getId(),query,size,(page-1)*size)),
                page,size,ledger.searchCount(account.getId(),query));
    }

    /** 分页读取本人预留与释放记录，仅展示而不提供手工资金变更。 */
    public PageResult<Reservation> reservations(BusinessActor actor,int page,int size) {
        PageResult.validate(page,size);var account=accounts.findUser(actor.userId());
        if(account==null)return new PageResult<>(List.of(),page,size,0);
        return new PageResult<>(reservations.list(account.getId(),size,(page-1)*size).stream().map(WalletViews::reservation).toList(),page,size,reservations.count(account.getId()));
    }

    /** 管理员在同一快照中核对指定用户和全局资金一致性，只报告差异，不自动改余额或删除流水。 */
    public Reconciliation reconcile(long userId,BusinessActor actor) {
        actor.require("ADMIN");
        if(accounts.userExists(userId)!=1)throw new ResponseStatusException(HttpStatus.NOT_FOUND,"账号不存在");
        var account=accounts.findUser(userId);Summary summary=WalletViews.summary(account);
        long available=account==null?0:ledger.balance(account.getId(),"AVAILABLE");
        long frozen=account==null?0:ledger.balance(account.getId(),"FROZEN");
        long held=account==null?0:reservations.reserved(account.getId());
        long unbalanced=ledger.unbalancedTransactions(),mismatched=ledger.mismatchedAccounts(),net=accounts.globalNet();
        boolean consistent=summary.availableFen()==available && summary.frozenFen()==frozen && frozen==held && unbalanced==0 && mismatched==0 && net==0;
        return new Reconciliation(userId,summary,available,frozen,held,unbalanced,mismatched,net,consistent);
    }
}
