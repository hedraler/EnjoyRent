package com.enjoyrent.catalog.service;

import tools.jackson.databind.JsonNode;

/** A revocable reference for the exact name of an approved public community, never a GPS fix. */
final class PublicEntrance {
    private PublicEntrance() {}

    static String reference(long property, long version, JsonNode input) {
        String community=input.path("community").asString("");
        if(property<=0 || version<0 || !input.path("city").asString("").matches("杭州市?")
                || !input.path("district").asString("").matches("[\\p{IsHan}]{1,6}区")
                || !community.matches("[\\p{IsHan}A-Za-z]{2,25}")
                || community.matches(".*(演示小区|测试小区|门牌|住址|地址|单元|幢|号楼|号院|栋|房间|手机号).*"))return null;
        return "hz-"+property+"-v"+version;
    }
}
