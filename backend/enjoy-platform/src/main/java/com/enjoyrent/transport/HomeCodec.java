package com.enjoyrent.transport;

import com.enjoyrent.transport.Workspace.Home;
import java.math.BigDecimal;
import tools.jackson.databind.JsonNode;

/** 将不同版本的房源快照裁剪为工作台兼容的字段集合。调用方先核验房东归属。 */
public final class HomeCodec {
    private HomeCodec() {}
    public static Home read(long property, Long unitId, JsonNode snapshot) {
        var input = snapshot.path("input");
        var units = snapshot.path("units");
        Long rent = null;
        BigDecimal area = null;
        String unitName = unitId == null ? "" : "出租对象 #" + unitId;
        for (var unit : units) {
            if (unitId != null && unit.path("id").asLong() != unitId) continue;
            if (unit.path("monthlyRentFen").isNumber()) {
                long value = unit.path("monthlyRentFen").asLong();
                rent = rent == null ? value : Math.min(value, rent);
            }
            if (unitId != null || units.size() == 1) {
                unitName = unit.path("name").asText(unitName);
                if (unit.path("area").isNumber()) area = unit.path("area").decimalValue();
            }
        }
        var photo = input.path("photoFileIds").path(0);
        return new Home(property, unitId, input.path("title").asText("房源 #" + property),
                unitName, input.path("city").asText(""), input.path("district").asText(""), input.path("address").asText(""),
                input.path("rentalMode").asText(""), area, rent, units.size(), photo.isIntegralNumber() && photo.asLong() > 0 ? photo.asLong() : null);
    }
}
