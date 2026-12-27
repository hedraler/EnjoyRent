package com.enjoyrent.catalog.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 房源主记录，保存发布账号、稳定产权人、固定出租模式及当前版本状态。内容保存于不可变版本表，主记录控制审核、上架和并发写入。 */
@Getter @Setter @TableName("rental_property")
public class RentalProperty {
    @TableId(type=IdType.AUTO) private Long id;
    private Long ownerUserId;
    private Long verifiedOwnerId;
    private String rentalMode;
    private String addressKey;
    private String status;
    private Boolean published;
    private Long version;
    private Integer revisionNumber;
    @TableField(insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private Instant createdAt;
    @TableField(insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private Instant updatedAt;
}
