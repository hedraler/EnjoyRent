package com.enjoyrent.owner.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 房东认证申请的持久化实体，记录申请人、姓名、私有材料和审核结果。只向申请人及管理员提供，不保存原始证件号码。 */
@Getter @Setter @TableName("owner_application")
public class OwnerApplication {
    @TableId(type = IdType.AUTO) private Long id;
    private Long applicantUserId;
    private String legalName;
    private String identityFileIdsJson;
    private String status;
    private String reviewReason;
    private Long reviewerUserId;
    private Long verifiedOwnerId;
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER) private Instant createdAt;
    private Instant reviewedAt;
}
