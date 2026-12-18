package com.enjoyrent.agent;

import com.enjoyrent.booking.dto.BookingContracts.*;
import com.enjoyrent.booking.service.AssistantBookingService;
import com.enjoyrent.booking.service.AssistantBookingService.*;
import com.enjoyrent.booking.service.BookingService;
import com.enjoyrent.catalog.dto.CatalogContracts.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.business.BusinessStore.Row;
import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.service.PromotionService;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 覆盖跨项目边界的字段投影、租客权限、金额、单元版本和重放。 */
class AssistantServiceTest {
    private final BusinessActor actor = new BusinessActor(7, Set.of("ROLE_USER"));
    private final BusinessStore db = mock(BusinessStore.class);
    private final BookingService bookings = mock(BookingService.class);
    private final PromotionService promotion = mock(PromotionService.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AssistantCatalog catalog = new AssistantCatalog(db, json);
    private final AssistantBookingService service = new AssistantBookingService(db, bookings, promotion, json);
    private final Instant visit = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MINUTES);
    private final Selection selection = new Selection(21, 31, 9, 139955, visit);
    private final UUID request = UUID.randomUUID();

    private Row unit(long id, boolean rented) {
        var input = new Write(RentalMode.ROOM, "分间出租", "杭州", "拱墅区", "测试小区",
                "非公开门牌", "整套概况", 888L, List.of(11L), List.of());
        var details = new UnitDetails("南", "房间有独立阳台", List.of(23L), FacilityUse.PRIVATE,
                FacilityUse.SHARED, true, FacilityUse.SHARED);
        var current = new UnitView(31L, "A", "南卧", new BigDecimal("13.25"), 139955, details);
        var old = new UnitView(32L, "B", "北卧", new BigDecimal("12.00"), 129955, null);
        var snapshot = json.writeValueAsString(new Snapshot(input, List.of(current, old)));
        return new Row(Map.of("unit_id", id, "id", 21L, "version", 9L, "rented", rented,
                "snapshot_json", snapshot));
    }

    @Test
    void onlyProjectsPublicAttributesOfCurrentVacancies() {
        when(db.list(anyString(), eq(7L), eq(7L), eq(0L), eq(100)))
                .thenReturn(List.of(unit(31, false), unit(32, true), unit(33, false)));
        var page = catalog.inventory(0, actor);
        assertNull(page.next());
        assertEquals(1, page.items().size());
        var item = page.items().getFirst();
        assertEquals(31, item.unitId());
        assertEquals(21, item.propertyId());
        assertEquals("南卧", item.unitName());
        assertEquals("房间有独立阳台", item.description());
        assertEquals(23, item.photoFileId());
        assertEquals(139955, item.monthlyRentFen());
        assertTrue(item.bath());
        var wire = json.writeValueAsString(item);
        assertFalse(wire.contains("非公开门牌") || wire.contains("ownershipFileId") || wire.contains("owner"));
        verify(db).list(contains("p.published=TRUE"), eq(7L), eq(7L), eq(0L), eq(100));
        verifyNoMoreInteractions(db);
    }

    @Test
    void checkKeepsSelectionOrderAndDoesNotGuessMissingFacilities() {
        when(db.list(anyString(), any(Object[].class)))
                .thenReturn(List.of(unit(31, true), unit(32, false), unit(33, false)));
        var results = catalog.check(List.of(32L, 33L, 31L, 34L), actor);
        assertEquals(List.of("AVAILABLE", "OFFLINE", "RENTED", "OFFLINE"),
                results.stream().map(AssistantCatalog.Check::availability).toList());
        assertNull(results.getFirst().unit().bath());
        assertEquals(11, results.getFirst().unit().photoFileId());
        assertTrue(results.stream().skip(1).allMatch(r -> r.unit() == null));
        assertThrows(ResponseStatusException.class, () -> catalog.check(List.of(31L, 31L), actor));
        assertThrows(ResponseStatusException.class, () -> catalog.inventory(-1, actor));
    }

    @Test
    void previewVerifiesSelectedUnitAndNeverSubmits() {
        var row = unit(31, false);
        when(promotion.lockUnit(31)).thenReturn(row);
        var window = service.preview(selection, actor);
        assertEquals(5000, window.feeFen());
        assertTrue(visit.isAfter(window.earliest()) && visit.isBefore(window.latest()));
        verify(bookings).available(row);
        verifyNoMoreInteractions(bookings);
        when(promotion.self(row, actor.userId())).thenReturn(true);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> service.preview(selection, actor)).getStatusCode().value());
    }

    @Test
    void rejectsStaleMoneyVersionPropertyAndMissingExplicitConfirmation() {
        when(promotion.lockUnit(31)).thenReturn(unit(31, false));
        for (var changed : List.of(new Selection(21,31,9,139900,visit),
                new Selection(21,31,8,139955,visit), new Selection(22,31,9,139955,visit))) {
            assertEquals(409, assertThrows(ResponseStatusException.class,
                    () -> service.confirm(new Confirmation(changed, request, 5000, true), actor)).getStatusCode().value());
        }
        assertThrows(ResponseStatusException.class,
                () -> service.confirm(new Confirmation(selection, request, 5000, false), actor));
        assertThrows(ResponseStatusException.class,
                () -> service.confirm(new Confirmation(selection, request, 50, true), actor));
        verify(bookings, never()).create(any(), any());
    }

    @Test
    void replayAfterRescheduleUsesOriginalRequestAndPlatformChecks() {
        var created = mock(Booking.class);
        when(created.id()).thenReturn(61L);
        when(created.unitId()).thenReturn(31L);
        when(created.propertyId()).thenReturn(21L);
        when(created.startsAt()).thenReturn(visit.plusSeconds(3600));
        when(created.status()).thenReturn("ACCEPTED");
        when(db.one(contains("tenant_user_id=? AND request_id=?"), eq(7L), eq(request.toString())))
                .thenReturn(new Row(Map.of("id", 61L, "unit_id", 31L, "property_id", 21L,
                        "starts_at", Timestamp.from(visit), "status", "ACCEPTED")));
        when(bookings.create(new Create(31, visit, request), actor)).thenReturn(created);
        var receipt = service.confirm(new Confirmation(selection, request, 5000, true), actor);
        var sequence = inOrder(promotion, db, bookings);
        sequence.verify(promotion).lockUnit(31);
        sequence.verify(db).one(anyString(), eq(7L), eq(request.toString()));
        sequence.verify(bookings).create(new Create(31, visit, request), actor);
        verify(bookings, never()).available(any());
        assertEquals(61L, receipt.id());
        assertEquals("ACCEPTED", receipt.status());
        assertEquals(visit.plusSeconds(3600), receipt.startsAt());
        assertNull(service.lookup(request, new BusinessActor(8, Set.of())));
    }
}
