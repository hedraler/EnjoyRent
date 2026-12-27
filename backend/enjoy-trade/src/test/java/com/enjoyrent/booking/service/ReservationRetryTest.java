package com.enjoyrent.booking.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static com.enjoyrent.booking.service.TradeReservations.*;
import static org.junit.jupiter.api.Assertions.*;

class ReservationRetryTest {
    private void rejected(int code, String state, boolean live, boolean pending) {
        var failure = assertThrows(ResponseStatusException.class, () -> recoveryFor(state, live, pending));
        assertEquals(code, failure.getStatusCode().value());
    }

    @Test void livePreparationStillBelongsToItsCaller() {
        rejected(409, "PREPARE", true, false);
        rejected(409, "PREPARE", true, true);
    }

    @Test void onlyExpiredPreparationOrAbortedWorkCanCompensate() {
        assertEquals(Recovery.COMPENSATE, recoveryFor("PREPARE", false, false));
        assertEquals(Recovery.COMPENSATE, recoveryFor("ABORT", true, false));
        assertEquals(Recovery.COMPENSATE, recoveryFor("ABORT", false, false));
    }

    @Test void committedBookingOnlyResynchronizesPendingRevision() {
        assertEquals(Recovery.SYNCHRONIZE, recoveryFor("CONFIRM", false, true));
        assertEquals(Recovery.SYNCHRONIZE, recoveryFor("DONE", false, true));
        rejected(409, "CONFIRM", false, false);
    }

    @Test void legacyLinkCanHaveNoAttempt() {
        assertEquals(Recovery.SYNCHRONIZE, recoveryFor(null, false, true));
        rejected(404, null, false, false);
    }

    @Test void terminalOperationsCannotReenterPreparation() {
        rejected(404, "VOID", false, false);
        rejected(404, "VOID", false, true);
        rejected(404, "DONE", false, false);
        rejected(404, "INVALID", false, true);
    }
}
