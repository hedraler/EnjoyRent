package com.enjoyrent.catalog.service;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class PublicEntranceTest {
    @Test void noPrivateStreetNumberOrOtherCity() {
        var doc=new ObjectMapper().createObjectNode().put("city","杭州市").put("district","滨江区");
        assertNull(PublicEntrance.reference(7,5,doc));
        assertNull(PublicEntrance.reference(7,5,doc.put("community","测试路23号")));
        assertNull(PublicEntrance.reference(7,5,doc.put("community","测试花园六幢")));
        assertEquals("hz-7-v5",PublicEntrance.reference(7,5,doc.put("community","示例花园")));
        assertEquals("hz-7-v5",PublicEntrance.reference(7,5,doc.put("city","杭州")));
        assertNull(PublicEntrance.reference(7,5,doc.put("city","其他市")));
    }
}
