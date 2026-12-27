package com.enjoyrent.booking.dto;

import com.enjoyrent.transport.Attribution.Source;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.*;
import lombok.With;
import java.time.Instant;
import java.util.*;

/** 预约、到场、成交和奖励接口契约，定义版本化操作与服务端状态的只读视图。付款金额、归属、截止时间和奖励全部由后端确定，输入不接受可冒充的业务身份。 */
public final class BookingContracts {
    /** 禁止实例化契约容器。 */
    private BookingContracts(){}
    /** 新预约请求，UUID用于网络失败后的原操作重试。 */
    public record Create(@Positive long unitId,@NotNull Instant startsAt,@NotNull UUID requestId,
                         @Positive Long propertyId,@PositiveOrZero Long revision,@Positive Long monthlyRentFen){
        public Create(long unitId,Instant startsAt,UUID requestId){this(unitId,startsAt,requestId,null,null,null);}
    }
    /** 改约只允许变更看房时间，不接收付款期限、推广来源或资金参数。 */
    public record Reschedule(@NotNull @PositiveOrZero Long version, @NotNull Instant startsAt,
                             @NotBlank @Size(max=500) String reason) {
        /** 去掉改约事由首尾的空白，保留空值供必填校验识别。 */
        public Reschedule { reason=reason==null ? null : reason.strip(); }
    }
    /** 提交接受、拒绝或撤回改约时看到的预约版本，避免误处理新提议。 */
    public record RescheduleDecision(@NotNull @PositiveOrZero Long version) {}
    /** 向预约双方展示提议人、拟定的看房时间和改约原因。 */
    public record ProposedTime(long proposedByUserId, Instant startsAt, String reason) {}
    /** 带并发版本和原因的普通状态变更。 */
    public record Action(@Min(0) long version,@NotBlank @Size(max=500) String reason){}
    /** 房东核验租客出示的一次性到场码。 */
    public record Verify(@Min(0) long version,@NotBlank @Pattern(regexp="[a-f0-9]{32}") String code){}
    /** 租客本人取得的短期一次性核验码，禁止缓存。 */
    public record Code(String code, Instant expiresAt, Instant issuedAt){}
    /** 公开出租状态，仅返回当前已审核上架版本中房间的可预约状态。 */
    public record Availability(long unitId,String status){}
    /** 管理员对争议预约的明确判断，必须提供独立核查依据。 */
    public record Review(@Min(0) long version,@NotBlank @Pattern(regexp="ARRIVED|REFUND|NO_SHOW") String outcome,@NotBlank @Size(min=10,max=1000) String reason,@NotNull @Size(max=3) List<@NotNull @Positive Long> evidenceFileIds){
        /** 在长度校验前去掉核查依据首尾的空白，避免空白被计入有效字数。 */
        public Review { reason=reason==null ? null : reason.strip(); }
        /** 无需额外凭证的到场或退款核查使用空证据列表，爽约仍由服务强制要求独立凭证。 */
        public Review(long version,String outcome,String reason){this(version,outcome,reason,List.of());}
    }
    /** 成交双方分别确认签约、线下首租付款并提交本人私有凭证。 */
    public record Confirm(@Min(0) long version,@AssertTrue boolean signed,@AssertTrue boolean firstRentPaid,@NotEmpty @Size(max=3) List<@NotNull @Positive Long> evidenceFileIds){}
    /** 成交审核或争议结论，理由用于追溯人工处理依据。 */
    public record Decision(@Min(0) long version,@NotNull Boolean approve,@NotBlank @Size(min=10,max=1000) String reason) {
        /** 统一整理审核意见首尾的空白，供理由校验与审计记录使用。 */
        public Decision { reason=reason==null ? null : reason.strip(); }
    }
    /** 参与方可读预约视图，不包含产权材料或到场码摘要。仅管理队列返回审核回避标志。 */
    public record Booking(long id,long unitId,long propertyId,long tenantUserId,long ownerUserId,String title,String address,
                          Instant startsAt,String status,long version,Source source,Long arrivalReservationId,Instant paymentDeadline,
                          String paymentStatus,Instant arrivedAt,String reviewReason,Instant createdAt,String community,
                          String unitName,String city,String district,Long coverFileId,long depositFen,Instant acceptedAt,
                          ProposedTime reschedule,Instant noShowReportedAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String arrivalReleaseStatus,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewBlocked){}
    /** 成交意向视图，仅对上传者本人及管理员显示相应私有凭证引用。 */
    public record Intent(long id,long bookingId,long unitId,long tenantUserId,long ownerUserId,String status,long version,
                         Instant deadline,boolean ownerConfirmed,boolean tenantConfirmed,List<Long> ownerEvidence,
                         List<Long> tenantEvidence,Source source,String reviewReason,Long contractId,OrderHome home,
                         String contractStatus,Instant ownerSignedAt,Instant tenantSignedAt,Long firstBillId,
                         String ownerName,String tenantName,
                         @With @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewBlocked){}
    /** 奖励视图，区分已满足条件、异议冻结和已经模拟结算。 */
    public record Reward(long id, long bookingId, Long intentId, String kind, long ownerUserId, long creatorUserId,
                         long grossFen, long feeFen, long netFen, String status, Instant eligibleAt,
                         String reason, boolean reversed, long version, boolean reviewBlocked) {}

    /** 原租客可单独提出异议的奖励状态。排除出资方、创作者的财务明细和他人的处理意见。 */
    public record TenantReward(long id, long bookingId, String kind, String status,
                               Instant eligibleAt, boolean reversed, long version) {}
}
