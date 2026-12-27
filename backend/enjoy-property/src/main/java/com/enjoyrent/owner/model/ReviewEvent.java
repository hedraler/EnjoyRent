package com.enjoyrent.owner.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 不可变审核事件，记录房东申请或房源版本的审核人、决定、原因和时间。服务只新增事件，为管理与争议核查保留历史。 */
@Getter @Setter @TableName("review_event")
public class ReviewEvent {
    @TableId(type = IdType.AUTO) private Long id;
    private String subjectType;
    private Long subjectId;
    private Integer revisionNumber;
    private Long reviewerUserId;
    private String decision;
    private String reason;
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER) private Instant createdAt;
}
