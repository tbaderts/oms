package org.example.oms.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.example.oms.repository.AccountRepository;
import org.example.oms.repository.InstrumentRepository;
import org.junit.jupiter.api.Test;

/** SPEC-0102: the reference data lookups the instrument-known and account-known rules use. */
class ReferenceDataServiceTest {

    private final InstrumentRepository instruments = mock(InstrumentRepository.class);
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final ReferenceDataService service = new ReferenceDataService(instruments, accounts);

    @Test
    void nullOrBlankIsNeverKnownAndNotLookedUp() {
        assertFalse(service.isActiveInstrument(null));
        assertFalse(service.isActiveInstrument(" "));
        assertFalse(service.isActiveAccount(null));
        assertFalse(service.isActiveAccount(""));
        verifyNoInteractions(instruments, accounts);
    }

    @Test
    void delegatesToTheActiveLookups() {
        when(instruments.existsBySymbolAndActiveTrue("AAPL")).thenReturn(true);
        when(accounts.existsByAccountIdAndActiveTrue("ACC-1")).thenReturn(true);

        assertTrue(service.isActiveInstrument("AAPL"));
        assertFalse(service.isActiveInstrument("ZZZZ"));
        assertTrue(service.isActiveAccount("ACC-1"));
        assertFalse(service.isActiveAccount("ACC-NOPE"));
    }
}
