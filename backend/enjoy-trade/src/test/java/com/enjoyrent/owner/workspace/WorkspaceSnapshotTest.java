package com.enjoyrent.owner.workspace;

import com.enjoyrent.booking.service.TradeDirectory;
import com.enjoyrent.common.business.BusinessStore;
import com.enjoyrent.common.security.BusinessActor;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkspaceSnapshotTest {
    private final BusinessStore db = mock(BusinessStore.class);
    private final TradeDirectory directory = mock(TradeDirectory.class);
    private final BusinessActor owner = new BusinessActor(17,Set.of("ROLE_OWNER"));

    private OwnerWorkspaceService fixture(WorkspaceReads reads) {
        var service = new OwnerWorkspaceService(db,new ObjectMapper(),directory,reads);
        ReflectionTestUtils.setField(service,"snapshot",true);
        return service;
    }

    @Test void rejectBeforeAnySqlOrRemoteWork() {
        try (var reads = new WorkspaceReads(true)) {
            var service = fixture(reads);
            assertThrows(ResponseStatusException.class,()->service.overview(new BusinessActor(17,Set.of("ROLE_TENANT")),0,1,1));
            assertThrows(ResponseStatusException.class,()->service.overview(owner,-1,1,1));
            assertThrows(ResponseStatusException.class,()->service.overview(owner,1,1,51));
            verifyNoInteractions(db,directory);
        }
    }

    @Test void noRetryOrEmptyDefaultForFailedDatabaseRead() {
        try (var reads = new WorkspaceReads(false)) {
            var service = fixture(reads);
            when(db.postgres()).thenReturn(true);
            when(db.list(startsWith("WITH totals"),any(Object[].class)))
                    .thenThrow(new DataAccessResourceFailureException("fixture"));
            assertThrows(DataAccessResourceFailureException.class,()->service.overview(owner,1,3,20));
            verify(db).postgres();
            verify(db).list(startsWith("WITH totals"),any(Object[].class));
            verifyNoMoreInteractions(db);
            verifyNoInteractions(directory);
        }
    }

    @Test void noMisinterpretationOfUnknownResultTags() {
        try (var reads = new WorkspaceReads(false)) {
            var service = fixture(reads);
            when(db.postgres()).thenReturn(true);
            when(db.list(startsWith("WITH totals"),any(Object[].class)))
                    .thenReturn(List.of(new BusinessStore.Row(Map.of("kind","unexpected"))));
            assertThrows(IllegalStateException.class,()->service.overview(owner,1,3,20));
            verifyNoInteractions(directory);
        }
    }
}
