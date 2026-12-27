package com.enjoyrent.booking.dto;

import tools.jackson.databind.JsonNode;

/** 订单固定版本中的出租单元。历史版本缺少房间照片时沿用房源首图。 */
public record OrderHome(String title, String community, String unitName, String city, String district, Long coverFileId) {
    public static OrderHome from(JsonNode snapshot, long unitId) {
        var input = snapshot.path("input");
        var cover = input.path("photoFileIds").path(0);
        String unitName = "";
        for (var unit : snapshot.path("units")) {
            if (unit.path("id").asLong(0) == unitId) {
                unitName = unit.path("name").asString("");
                var unitCover = unit.path("details").path("photoFileIds").path(0);
                if (unitCover.asLong(0) > 0) cover = unitCover;
                break;
            }
        }
        return new OrderHome(input.path("title").asString(""), input.path("community").asString(""), unitName,
                input.path("city").asString(""), input.path("district").asString(""),
                cover.asLong(0) > 0 ? cover.asLong() : null);
    }
}
