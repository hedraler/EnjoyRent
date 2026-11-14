package com.enjoyrent.owner.dto;

import com.enjoyrent.owner.model.ReviewEvent;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

/** 房东认证接口的数据契约，集中定义提交、审核和查询数据。请求不能指定申请人、角色或稳定产权人ID，敏感证件号只用于审核时计算摘要。 */
public final class OwnerContracts {
    /** 阻止实例化契约容器。 */
    private OwnerContracts() { }

    /** 房东认证提交数据，承载真实姓名及本人上传的身份材料文件ID。 */
    public record Submit(@NotBlank @Size(max=80) String legalName,
                         @NotEmpty @Size(max=3) List<@NotNull @Positive Long> identityFileIds) { }

    /** 管理员审核数据，承载决定与原因；通过时临时提交证件号码用于同人身份识别，不落库或回显。 */
    public record Review(@NotNull Boolean approve, @NotBlank @Size(max=500) String reason,
                         @Size(max=18) String identityNumber) {
        /** 隐藏审核中临时使用的证件号码，避免对象日志泄露。 */
        @Override public String toString() { return "Review[approve=" + approve + ", identityNumber=***]"; }
    }

    /** 房东申请查询结果，向申请人或管理员提供材料、状态与审核历史，不返回证件摘要或原始号码。 */
    public record View(Long id, Long applicantUserId, String legalName, List<Long> identityFileIds,
                       String status, String reviewReason, Long verifiedOwnerId, Instant createdAt,
                       Instant reviewedAt, List<ReviewEvent> history) { }
}
