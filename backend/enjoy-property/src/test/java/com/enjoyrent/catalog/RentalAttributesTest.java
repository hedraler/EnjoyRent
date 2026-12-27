package com.enjoyrent.catalog;

import com.enjoyrent.catalog.dto.CatalogContracts.UnitDetails;
import com.enjoyrent.common.business.PublicRental;
import com.enjoyrent.common.business.RentalAttributes;
import com.enjoyrent.rpc.Wire;
import com.enjoyrent.rpc.v1.Unit;
import com.enjoyrent.transport.Inventory.Listing;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

class RentalAttributesTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void legacyAndExplicitNegativesRemainDistinct() {
        var old = json.readValue("{\"description\":\"两室，允许养猫\"}", UnitDetails.class);
        assertNull(old.attributes());
        assertFalse(json.readTree(json.writeValueAsString(old)).has("attributes"));
        var typed = json.readValue("""
                {"description":"文案不是设施凭证","attributes":{"rooms":1,"halls":0,
                  "desk":false,"petPolicy":"NO_CATS","balcony":true}}
                """, UnitDetails.class);
        assertEquals(0, typed.attributes().halls());
        assertEquals(Boolean.FALSE, typed.attributes().desk());
        assertNull(typed.attributes().lift());
        assertEquals(RentalAttributes.PetPolicy.NO_CATS, typed.attributes().petPolicy());
        assertEquals(typed, json.readValue(json.writeValueAsString(typed), UnitDetails.class));
    }

    @Test void forbidCoercionAndUnexpectedFields() {
        for (String entry : List.of("\"rooms\":0","\"rooms\":10","\"halls\":5","\"halls\":-1",
                "\"rooms\":1.3","\"rooms\":\"2\"","\"petPolicy\":0","\"petPolicy\":\"ANY\"",
                "\"light\":1","\"desk\":\"false\"","\"privateContact\":\"blocked\"")) {
            assertThrows(RuntimeException.class, () -> json.readValue(
                    "{\"attributes\":{" + entry + "}}", UnitDetails.class), entry);
        }
    }

    @Test void snapshotAndWireUseOnlyVisibleUnoccupiedUnit() throws Exception {
        String snapshot = """
                {"input":{"title":"广告","city":"杭州","district":"西湖区","community":"合成小区","description":"允许养猫"},
                 "units":[{"id":31,"name":"A","monthlyRentFen":220000,"area":23.5,
                    "details":{"attributes":{"rooms":2,"halls":0,"desk":false,"petPolicy":"NO_PETS"}}},
                   {"id":32,"name":"B","monthlyRentFen":330000,"area":35,"details":{"attributes":{"desk":true}}},
                   {"id":33,"name":"C","monthlyRentFen":300000,"area":30}]}
                """;
        var ids = List.of(31L,32L,33L);
        var row = new Listing(88,10,12L,11,4,true,"ROOM",snapshot,ids,List.of(32L), Instant.EPOCH);
        var published = PublicRental.available(json,row,ids);
        assertEquals(List.of(31L,33L), List.copyOf(published.keySet()));
        var wire = new Wire(json);
        var msg = (Unit)wire.encode(Unit.newBuilder(),published.get(31L));
        var a = Unit.parseFrom(msg.toByteArray()).getAttributes();
        assertTrue(a.hasDesk());
        assertFalse(a.getDesk());
        assertTrue(a.hasHalls());
        assertEquals(0,a.getHalls());
        assertFalse(a.hasQuiet());
        assertEquals("NO_PETS",a.getPetPolicy());
        var old = (Unit)wire.encode(Unit.newBuilder(),published.get(33L));
        assertFalse(old.hasAttributes());
        assertFalse(json.readTree(json.writeValueAsString(published.get(33L))).has("attributes"));
        var hidden = new Listing(88,10,12L,12,4,false,"ROOM",snapshot,ids,List.of(),Instant.EPOCH);
        assertTrue(PublicRental.available(json,hidden,ids).isEmpty());
    }
}
