package com.enjoyrent.catalog.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;
import java.time.Instant;

/** 房源内容的不可变版本，保存地址、产权材料、公开图片与出租对象快照。每次编辑新增版本，为审核及未来预约保留原内容，不覆盖旧快照。 */
@Getter @Setter @TableName("property_revision")
public class PropertyRevision {
    @TableId(type=IdType.AUTO) private Long id;
    private Long propertyId;
    private Integer revisionNumber;
    private String snapshotJson;
    @TableField(insertStrategy=FieldStrategy.NEVER, updateStrategy=FieldStrategy.NEVER) private Instant createdAt;
}
