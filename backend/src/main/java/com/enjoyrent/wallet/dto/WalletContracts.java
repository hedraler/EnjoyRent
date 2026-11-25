package com.enjoyrent.wallet.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 推广资金接口及内部预留契约，定义整数分余额、本人流水和服务器充值套餐。请求不能指定入账金额、资金对手账户或任意用户余额。 */
public final class WalletContracts {
    /** 阻止实例化数据契约容器。 */
    private WalletContracts() { }

    /** 预留资金的业务用途，分别保障到场和成交奖励，两种用途独立记账。 */
    public enum Purpose { ARRIVAL_REWARD, DEAL_REWARD }

    /** 个人推广资金概览，未开户时返回零余额，金额单位固定为人民币分。 */
    public record Summary(Long accountId, String currency, long availableFen, long frozenFen, long version) { }

    /** 用户可见的余额变动分录，不包含系统对手账户或其他用户信息。 */
    public record Entry(String bucket, long deltaFen, long balanceAfter) { }

    /** 单笔业务流水响应，保留原始操作后余额以确保幂等重试结果稳定。 */
    public record Transaction(Long id, String kind, String businessType, String businessKey, long amountFen,
                              long availableAfter, long frozenAfter, String note, Instant createdAt, List<Entry> entries) { }

    /** 个人可见的预留状态，用于解释冻结余额及关联对应的资金流水。 */
    public record Reservation(Long id, Purpose purpose, String businessKey, long amountFen, String status,
                              Long reserveTransactionId, Long releaseTransactionId, Instant createdAt, Instant releasedAt) { }

    /** 模拟充值请求，仅接收固定套餐编码及本次操作UUID，相同请求必须沿用同一UUID。 */
    public record TopUp(@NotBlank @Pattern(regexp="SMALL|MEDIUM|LARGE") String packageCode, @NotNull UUID requestId) { }

    /** 服务器提供的演示充值套餐，前端不能自行决定实际入账金额。 */
    public record Package(String code, String label, long amountFen) { }

    /** 演示充值能力，只有demo且不含prod环境时启用，服务端仍检查OWNER角色。 */
    public record TopUpOptions(boolean enabled, List<Package> packages) { }

    /** 管理员一致性核对结果，比较用户投影、分录和有效预留，并检查全局业务分录守恒。 */
    public record Reconciliation(long userId, Summary account, long ledgerAvailableFen, long ledgerFrozenFen,
                                  long reservedFen, long unbalancedTransactions, long mismatchedAccounts, long globalAccountNetFen, boolean consistent) { }
}
