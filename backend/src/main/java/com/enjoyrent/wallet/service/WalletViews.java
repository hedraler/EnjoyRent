package com.enjoyrent.wallet.service;

import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.model.*;
import java.util.List;

/** 资金响应转换工具，负责把内部账户、业务流水和预留记录映射为本人可见数据。不返回内部幂等键、请求摘要或系统账户信息。 */
public final class WalletViews {
    /** 阻止实例化无状态转换工具。 */
    private WalletViews() { }

    /** 转换账户余额，尚未开户返回人民币零余额而不在GET请求中创建账户。 */
    public static Summary summary(WalletAccount account) {
        return account==null ? new Summary(null,"CNY",0,0,0)
                : new Summary(account.getId(),account.getCurrency(),account.getAvailableFen(),account.getFrozenFen(),account.getVersion());
    }

    /** 转换业务流水和已过滤到本人账户的分录。 */
    public static Transaction transaction(WalletTransaction transaction,List<WalletEntry> entries) {
        return new Transaction(transaction.getId(),transaction.getKind(),transaction.getBusinessType(),transaction.getBusinessKey(),
                transaction.getAmountFen(),transaction.getAvailableAfter(),transaction.getFrozenAfter(),transaction.getNote(),transaction.getCreatedAt(),
                entries.stream().map(e->new Entry(e.getBucket(),e.getDeltaFen(),e.getBalanceAfter())).toList());
    }

    /** 转换预留状态，明确区分仍冻结与已释放的业务。 */
    public static Reservation reservation(WalletReservation reservation) {
        return new Reservation(reservation.getId(),Purpose.valueOf(reservation.getPurpose()),reservation.getBusinessKey(),reservation.getAmountFen(),
                reservation.getStatus(),reservation.getReserveTransactionId(),reservation.getReleaseTransactionId(),reservation.getCreatedAt(),reservation.getReleasedAt());
    }
}
