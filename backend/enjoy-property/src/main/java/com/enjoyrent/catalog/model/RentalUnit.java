package com.enjoyrent.catalog.model;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Getter;
import lombok.Setter;

/** 出租对象的稳定标识，按房源与对象编码唯一保存。整租对应WHOLE对象，分间对应各房间，名称、面积和租金由版本快照承载。 */
@Getter @Setter @TableName("rental_unit")
public class RentalUnit {
    @TableId(type=IdType.AUTO) private Long id;
    private Long propertyId;
    private String unitCode;
}
