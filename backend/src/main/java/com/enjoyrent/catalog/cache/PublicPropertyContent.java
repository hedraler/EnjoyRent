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
    public PublicPropertyContent {
        province = province == null ? "" : province;
        photoFileIds = immutableList(photoFileIds);
        units = immutableList(units).stream().map(PublicPropertyContent::immutableUnit).toList();
    }

    static final class IncompleteList extends IllegalArgumentException {
        IncompleteList() { super("房源列表缺失或包含空成员"); }
    }

    private static <T> List<T> immutableList(List<T> values) {
        if (values == null || values.stream().anyMatch(Objects::isNull)) throw new IncompleteList();
        return List.copyOf(values);
    }

    private static UnitView immutableUnit(UnitView unit) {
        UnitDetails d = unit.details();
        if (d == null || d.photoFileIds() == null) return unit;
        var frozen = new UnitDetails(d.orientation(), d.description(), immutableList(d.photoFileIds()),
                d.toilet(), d.shower(), d.wifi(), d.washer());
        return new UnitView(unit.id(), unit.code(), unit.name(), unit.area(), unit.monthlyRentFen(), frozen);
    }

    public View asView() {
        return new View(id, version, revisionNumber, rentalMode, "APPROVED", true, title, city, district,
                community, null, description, null, photoFileIds, units, List.of(), updatedAt, province, null);
    }

    /** 详情和关联帖子共用当前公开版本中的出租单元。 */
    public UnitView requireUnit(long unitId) {
        return units.stream().filter(unit -> unit.id() == unitId).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "出租单元不存在或已下架"));
    }
}
