package com.enjoyrent.catalog.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.With;
import com.enjoyrent.common.business.RentalAttributes;

import com.enjoyrent.owner.model.ReviewEvent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** 房源HTTP接口与版本快照的数据契约，定义房源内容、出租对象及并发版本输入。公开响应将详细地址、产权材料和审核历史剔除，内部快照保存完整输入。 */
public final class CatalogContracts {
    /** 阻止实例化契约容器。 */
    private CatalogContracts() { }

    /** 出租方式枚举，同套住房创建后固定为整租或分间，本阶段不提供模式切换。 */
    public enum RentalMode { WHOLE, ROOM }

    /** 标明卫生间、淋浴或洗衣机等设备供该出租单元独用、共用或未配备。 */
    public enum FacilityUse { PRIVATE, SHARED, NONE }

    /** 单元自己的公开资料。旧版本未收集的字段保持为空。 */
    public record UnitDetails(@Size(max=20) String orientation, @Size(max=2000) String description,
                              @Size(max=10) List<@NotNull @Positive Long> photoFileIds,
                              FacilityUse toilet, FacilityUse shower, Boolean wifi, FacilityUse washer,
                              @Valid @JsonInclude(JsonInclude.Include.NON_NULL) RentalAttributes attributes) {
        public UnitDetails(String orientation, String description, List<Long> photoFileIds,
                           FacilityUse toilet, FacilityUse shower, Boolean wifi, FacilityUse washer) {
            this(orientation, description, photoFileIds, toilet, shower, wifi, washer, null);
        }
    }

    /** 出租对象输入，月租金使用整数分，面积保留最多两位小数。编码用于跨版本复用稳定对象ID。 */
    public record UnitInput(@NotBlank @Pattern(regexp="[A-Z0-9_-]{1,24}") String code,
                            @NotBlank @Size(max=40) String name,
                            @NotNull @DecimalMin("0.1") @DecimalMax("10000") @Digits(integer=5,fraction=2) BigDecimal area,
                            @Min(1) @Max(100000000) long monthlyRentFen, @Valid UnitDetails details) {
        /** 兼容仅提供编码、名称、面积和月租的单元输入，附加资料保持为空。 */
        public UnitInput(String code, String name, BigDecimal area, long monthlyRentFen) {
            this(code, name, area, monthlyRentFen, null);
        }
    }

    /** 房源内容输入，承载位置、说明、本人产权材料和公开图片，并明确整租或分间对象。归属及审核状态由后端确定。 */
    public record Write(@NotNull RentalMode rentalMode,
                        @NotBlank @Size(min=3,max=80) String title,
                        @NotBlank @Size(max=50) String city,
                        @NotBlank @Size(max=50) String district,
                        @NotBlank @Size(max=80) String community,
                        @NotBlank @Size(max=200) String address,
                        @NotBlank @Size(max=2000) String description,
                        @NotNull @Positive Long ownershipFileId,
                        @NotEmpty @Size(max=10) List<@NotNull @Positive Long> photoFileIds,
                        @NotEmpty @Size(max=20) List<@NotNull @Valid UnitInput> units,
                        @Size(max=50) String province) {
        /** 兼容历史房源输入，缺失省份保留为空而不推测地区。 */
        public Write(RentalMode rentalMode,String title,String city,String district,String community,String address,String description,Long ownershipFileId,List<Long> photoFileIds,List<UnitInput> units){this(rentalMode,title,city,district,community,address,description,ownershipFileId,photoFileIds,units,"");}
    }

    /** 房源更新输入，将完整内容与客户端读取的并发版本一并提交。 */
    public record Edit(@NotNull @Min(0) Long version, @NotNull @Valid Write content) { }

    /** 状态变更输入，用版本号防止旧页面覆盖新状态。 */
    public record Version(@NotNull @Min(0) Long version) { }

    /** 上下架输入，仅允许审核通过的当前版本发布。 */
    public record Publication(@NotNull @Min(0) Long version, @NotNull Boolean published) { }

    /** 房源审核输入，保存明确原因及管理员审核时看到的并发版本。 */
    public record Review(@NotNull @Min(0) Long version, @NotNull Boolean approve, @NotBlank @Size(max=500) String reason) { }

    /** 已分配稳定ID的出租对象数据，供公开展示及未来预约引用。 */
    public record UnitView(Long id, String code, String name, BigDecimal area, long monthlyRentFen, UnitDetails details) { }

    /** 同一公开版本中可跳转的其他房间。 */
    public record OtherRoom(long id, String name, BigDecimal area, long monthlyRentFen, Long coverFileId) { }

    /** 提供当前公开出租单元的基本位置与资料。分间房源附带同一版本下可切换的其他房间。 */
    public record PublicUnit(long propertyId, RentalMode rentalMode, String city, String district, String community,
                             UnitView unit, List<OtherRoom> otherRooms) { }

    /** 完整房源版本快照，将原始业务输入与本版本出租对象ID一起保存。仅供有权限的管理流程读取。 */
    public record Snapshot(Write input, List<UnitView> units) { }

    /** 房源查询响应，公开场景隐藏地址、产权材料和审核历史。回避标志仅由管理队列按本次查看人计算。 */
    public record View(Long id, long version, int revisionNumber, RentalMode rentalMode, String status,
                       boolean published, String title, String city, String district, String community,
                       String address, String description, Long ownershipFileId, List<Long> photoFileIds,
                       List<UnitView> units, List<ReviewEvent> history, Instant updatedAt, String province, Long housingApplicationId,
                       @With @JsonInclude(JsonInclude.Include.NON_NULL) Boolean reviewBlocked) { }

    /** 历史房源版本的管理响应，供房东及管理员核对不可变内容与审核事件。 */
    public record RevisionView(int revisionNumber, Snapshot snapshot, Instant createdAt) { }
}
