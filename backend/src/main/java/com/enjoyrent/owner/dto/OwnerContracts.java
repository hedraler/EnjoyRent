package com.enjoyrent.owner.dto;

import com.enjoyrent.owner.model.ReviewEvent;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import jakarta.validation.Valid;

/** 房东认证接口的数据契约，集中定义提交、审核和查询数据。请求不能指定申请人、角色或稳定产权人ID，敏感证件号只用于审核时计算摘要。 */
public final class OwnerContracts {
    /** 阻止实例化契约容器。 */
    private OwnerContracts() { }

    /** 首次双认证。身份证材料依次为人像面和国徽面，同一请求标识用于幂等重试。 */
    public record Submit(@NotBlank @Size(max=80) String legalName,
                         @NotNull @Size(min=2,max=2) List<@NotNull @Positive Long> identityFileIds,
                         @NotNull @Valid HousingMaterials housing, @NotNull UUID requestId) { }

    /** 首套和新增住房共用的三项产权材料，仅由本人及审核人员读取。 */
    public record HousingMaterials(@NotEmpty @Size(max=10) List<@NotNull @Positive Long> certificateFileIds,
                                  @NotBlank @Size(max=160) String certificateNumber,
                                  @NotBlank @Size(max=200) String propertyLocation) { }

    /** 已认证房东为另一套住房申请产权审核，姓名由服务端取得。 */
    public record AddHousing(@NotNull @Valid HousingMaterials housing, @NotNull UUID requestId) { }

    /** 产权审核决定，审核人按权利人姓名、单独所有、证号和坐落逐项人工核验。 */
    public record HousingReview(@NotNull Boolean approve, @NotBlank @Size(max=500) String reason) { }

    /** 产权申请私有视图，首套带所属身份申请编号，发布后带对应房源编号。仅审核队列返回本次查看人的回避标志。 */
    public record HousingView(long id, long applicantUserId, Long identityApplicationId, String legalName,
                              List<Long> certificateFileIds, String certificateNumber, String propertyLocation,
                              String status, String reviewReason, Instant createdAt, Instant reviewedAt,
                              Long rentalPropertyId, @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewBlocked) { }

    /** 管理员审核数据，承载决定与原因；通过时临时提交证件号码用于同人身份识别，不落库或回显。 */
    public record Review(@NotNull Boolean approve, @NotBlank @Size(max=500) String reason,
                         @Size(max=18) String identityNumber) {
        /** 隐藏审核中临时使用的证件号码，避免对象日志泄露。 */
        @Override public String toString() { return "Review[approve=" + approve + ", identityNumber=***]"; }
    }

    /** 房东申请查询结果，向申请人或管理员提供材料、状态与审核历史，不返回证件摘要或原始号码。 */
    public record View(Long id, Long applicantUserId, String legalName, List<Long> identityFileIds,
                       String status, String reviewReason, Long verifiedOwnerId, Instant createdAt,
                       Instant reviewedAt, List<ReviewEvent> history, HousingView firstHousing) { }
}
