package com.enjoyrent.catalog.cache;

import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** 可跨访客共享的已上架版本。产权材料、详细地址和审核记录不进入这个对象。 */
public record PublicPropertyContent(long id, long ownerUserId, @JsonProperty(required = true) long version, int revisionNumber,
                                    RentalMode rentalMode, String title, String province, String city,
                                    String district, String community, String description, List<Long> photoFileIds,
                                    List<UnitView> units, Instant updatedAt) {
    /** 统一旧房源的空省份，并复制照片和出租单元列表以供不同请求安全共享。 */
    public PublicPropertyContent {
        province = province == null ? "" : province;
        photoFileIds = immutableList(photoFileIds);
        units = immutableList(units).stream().map(PublicPropertyContent::immutableUnit).toList();
    }

    /** 标记公开房源快照缺少列表或含空成员的情形。解码时可据此将损坏的缓存当作未命中。 */
    static final class IncompleteList extends IllegalArgumentException {
        /** 给出列表不完整的原因，避免在异常中带出整条房源快照。 */
        IncompleteList() { super("房源列表缺失或包含空成员"); }
    }

    /** 检查列表及其成员均非空引用，并返回不可修改的副本。 */
    private static <T> List<T> immutableList(List<T> values) {
        if (values == null || values.stream().anyMatch(Objects::isNull)) throw new IncompleteList();
        return List.copyOf(values);
    }

    /** 复制单元详情中嵌套的照片列表，保留旧版未填写详情时的原有数据。 */
    private static UnitView immutableUnit(UnitView unit) {
        UnitDetails d = unit.details();
        if (d == null || d.photoFileIds() == null) return unit;
        var frozen = new UnitDetails(d.orientation(), d.description(), immutableList(d.photoFileIds()),
                d.toilet(), d.shower(), d.wifi(), d.washer(), d.attributes());
        return new UnitView(unit.id(), unit.code(), unit.name(), unit.area(), unit.monthlyRentFen(), frozen);
    }

    /** 公开房源不携带任何管理队列的审核人回避信息。 */
    public View asView() {
        return new View(id, version, revisionNumber, rentalMode, "APPROVED", true, title, city, district,
                community, null, description, null, photoFileIds, units, List.of(), updatedAt, province, null, null);
    }

    /** 详情和关联帖子共用当前公开版本中的出租单元。 */
    public UnitView requireUnit(long unitId) {
        return units.stream().filter(unit -> unit.id() == unitId).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "出租单元不存在或已下架"));
    }
}
