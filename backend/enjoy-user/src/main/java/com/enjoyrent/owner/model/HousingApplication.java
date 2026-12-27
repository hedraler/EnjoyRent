package com.enjoyrent.owner.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 房源产权认证记录。首套关联对应的身份申请，后续住房独立审核，获准后每条记录最多绑定一套出租房源。 */
@Getter @Setter @TableName("owner_housing_application")
public class HousingApplication {
    @TableId(type = IdType.AUTO) private Long id;
    private Long applicantUserId;
    private Long identityApplicationId;
    private String requestId;
    private String legalName;
    private String certificateFileIdsJson;
    private String certificateNumber;
    private String propertyLocation;
    private String status;
    private Long reviewerUserId;
    private String reviewReason;
    private Instant reviewedAt;
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER) private Instant createdAt;
    private Long rentalPropertyId;
    /** 仅审核列表联查，禁止写入申请记录。 */
    @TableField(exist = false) private Boolean reviewBlocked;
}
