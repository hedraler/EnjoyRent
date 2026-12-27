package com.enjoyrent.support;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.With;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
/** 通知、咨询、收藏与运营申诉的数据契约，负责定义有界文本和只读处理结果。业务对象归属及消息接收人由后端核实，私有证据不进入公开内容。 */
public final class SupportContracts {
    /** 禁止实例化契约容器。 */
    private SupportContracts(){}
    public record Report(@NotNull @Pattern(regexp="POST|PROPERTY|BOOKING|INTENT|REWARD") String subjectType,
                         @Positive long subjectId, @NotBlank @Size(min=10,max=1000) String reason,
                         @NotNull @Size(max=3) List<@NotNull @Positive Long> evidenceFileIds,@Positive Long unitId,UUID requestId) {
        /** 在校验举报或申诉理由的长度前去除首尾空白。 */
        public Report { reason=reason==null ? null : reason.strip(); }
    }
    /** 管理员保存独立核查结论，不通过此接口直接修改资金。 */
    public record Resolve(@Min(0) long version,@NotBlank @Size(min=10,max=1000) String resolution) {
        /** 在校验核查结论的长度前去除首尾空白。 */
        public Resolve { resolution=resolution==null ? null : resolution.strip(); }
    }
    /** 运营申诉私有视图。审核队列只补充当前审核人是否需要回避，不返回核对用的第三方账号或产权人编号。 */
    public record Case(long id, long reporterUserId, String subjectType, long subjectId, String reason,
                       List<Long> evidenceFileIds, String status, long version, String resolution, Instant createdAt, Long unitId,
                       @With @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewBlocked) {}
    /** 管理员操作历史，不包含Token、密码或文件存储键。 */
    public record Event(long id,Long actorUserId,String actorKind,String subjectType,long subjectId,String action,String detail,Instant createdAt){}
    /** 独立预约款历史，保持与推广钱包分开呈现。 */
    public record Deposit(long id,long bookingId,String kind,long amountFen,String reason,Instant createdAt){}
}
