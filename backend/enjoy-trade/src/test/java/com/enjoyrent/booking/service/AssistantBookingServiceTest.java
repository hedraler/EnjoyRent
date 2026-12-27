package com.enjoyrent.booking.service;

import com.enjoyrent.booking.service.AssistantBookingService.*;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AssistantBookingServiceTest {
    private final BusinessStore db=mock(BusinessStore.class);
    private final BookingService bookings=mock(BookingService.class);
    private final TradeDirectory directory=mock(TradeDirectory.class);
    private final AssistantBookingService service=new AssistantBookingService(db,bookings,directory);
    private final BusinessActor tenant=new BusinessActor(9,Set.of("ROLE_TENANT"));
    private final Selection selection=new Selection(17,19,2,306000,Instant.now().plusSeconds(90000));
    private final UUID requestId=UUID.randomUUID();

    @Test void inProgressIsRecoverableUsingTheSameId(){
        when(bookings.createChecked(any(),eq(tenant),eq(true))).thenThrow(new TradeReservations.InProgress());
        var input=new Confirmation(selection,requestId,DepositService.AMOUNT_FEN,true);
        var error=assertThrows(ResponseStatusException.class,()->service.confirm(input,tenant));
        assertEquals(503,error.getStatusCode().value());
        verify(bookings).createChecked(argThat(q->q.requestId().equals(requestId)
                && q.unitId()==19 && q.propertyId()==17 && q.monthlyRentFen()==306000 && q.revision()==2),
                eq(tenant),eq(true));
        verify(db).one(contains("tenant_user_id=? AND request_id=?"),eq(9L),eq(requestId.toString()));
    }
    @Test void unauthorisedActorAndTextCannotCreateOrLookUp(){
        var actor=new BusinessActor(9,Set.of("ROLE_OWNER"));
        assertThrows(ResponseStatusException.class,()->service.preview(selection,actor));
        assertThrows(ResponseStatusException.class,()->service.lookup(requestId,actor));
        assertThrows(ResponseStatusException.class,()->service.confirm(
                new Confirmation(selection,requestId,DepositService.AMOUNT_FEN,true),actor));
        assertThrows(ResponseStatusException.class,()->service.confirm(
                new Confirmation(selection,requestId,DepositService.AMOUNT_FEN,false),tenant));
        verifyNoInteractions(bookings,db,directory);
    }
    @Test void changedFeeStopsBeforeTheOrderWriter(){
        assertThrows(ResponseStatusException.class,()->service.confirm(
                new Confirmation(selection,requestId,DepositService.AMOUNT_FEN+1,true),tenant));
        verifyNoInteractions(bookings,directory);
    }
}
