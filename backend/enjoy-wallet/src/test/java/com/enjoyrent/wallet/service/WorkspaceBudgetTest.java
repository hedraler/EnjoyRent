package com.enjoyrent.wallet.service;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.wallet.mapper.WalletAccountMapper;
import com.enjoyrent.wallet.model.WalletAccount;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkspaceBudgetTest {
    @Test void missingAccountIsNotAStorageFailureAndTheActorRemainsBound() {
        var accounts=mock(WalletAccountMapper.class);
        var service=new WalletQueryService(accounts,null,null);
        var owner=new BusinessActor(17, Set.of("ROLE_OWNER"));
        assertThrows(ResponseStatusException.class,()->service.workspaceSummary(new BusinessActor(17,Set.of("ROLE_TENANT"))));
        verifyNoInteractions(accounts);
        assertEquals(service.summary(owner),service.workspaceSummary(owner));
        var a=new WalletAccount();
        a.setId(12L);
        a.setCurrency("CNY");
        a.setAvailableFen(6_000_000_001L);
        a.setFrozenFen(2345L);
        a.setVersion(4L);
        when(accounts.findUser(17)).thenReturn(a);
        assertEquals(service.summary(owner),service.workspaceSummary(owner));
        assertEquals(6_000_000_001L,service.workspaceSummary(owner).availableFen());
        when(accounts.findUser(17)).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThrows(DataAccessResourceFailureException.class,()->service.workspaceSummary(owner));
        verify(accounts,times(6)).findUser(17);
        verifyNoMoreInteractions(accounts);
    }
}
