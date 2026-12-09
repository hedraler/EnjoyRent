package com.enjoyrent.booking.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** 在线合同及分期租金的接口数据，传递固定条款、服务端签名和账单。签名、金额和参与者均由后端确定。 */
public final class ContractContracts {
    /** 禁止实例化数据契约容器。 */
    private ContractContracts() { }
    /** 房东发送模板合同，租期为完整日历月，付款周期可选择月、季、半年或年。 */
    public record Invite(@Min(0) long version,@NotNull LocalDate startDate,@Min(1) @Max(36) int termMonths,
                         @Min(1) @Max(12) int paymentCycleMonths,@Min(1) @Max(100000000) long monthlyRentFen) { }
    /** 租客确认当前展示的合同版本和内容，不能提交自定义签名。 */
    public record Sign(@Min(0) long version,@NotBlank @Pattern(regexp="[a-f0-9]{64}") String bodySha256) { }
    /** 可选抵扣预期用于拦截确认页与实际托管状态变化，金额和抵扣资格始终由服务端计算。 */
    public record Pay(@NotNull UUID requestId, Boolean expectedDepositCredit, @Positive Long couponId,
                      @PositiveOrZero Long expectedPaidFen) {
        /** 兼容只提供幂等标识的既有调用方。 */
        public Pay(UUID requestId) { this(requestId,null,null,null); }
        /** 兼容仅确认预约款抵扣的既有调用方。 */
        public Pay(UUID requestId,Boolean expectedDepositCredit) { this(requestId,expectedDepositCredit,null,null); }
    }
    /** 合同签名、条款及状态快照，仅参与双方和管理员可读。结束日期为不含当天的区间右端。 */
    public record Contract(long id,long intentId,long bookingId,long unitId,long ownerUserId,long tenantUserId,
                           String ownerUsername,String tenantUsername,long monthlyRentFen,LocalDate startDate,
                           LocalDate endDate,int termMonths,int paymentCycleMonths,String bodyText,String bodySha256,
                           String status,long version,Instant deadline,Instant ownerSignedAt,Instant tenantSignedAt,
                           String tenantSignature,long availableCreditFen,List<Bill> bills,OrderHome home) { }
    /** 分期账单及已支付金额，预约款抵扣只作用于首期，结束日期为不含当天。 */
    public record Bill(long id,int periodNo,LocalDate periodStart,LocalDate periodEnd,Instant dueAt,
                       long amountFen,String status,Instant paidAt,long creditFen,long paidFen,Long paymentId,
                       Long couponId,long couponDiscountFen) {
        /** 既有无券账单的优惠额为零。 */
        public Bill(long id,int periodNo,LocalDate periodStart,LocalDate periodEnd,Instant dueAt,long amountFen,
                    String status,Instant paidAt,long creditFen,long paidFen,Long paymentId) {
            this(id,periodNo,periodStart,periodEnd,dueAt,amountFen,status,paidAt,creditFen,paidFen,paymentId,null,0);
        }
    }
}
