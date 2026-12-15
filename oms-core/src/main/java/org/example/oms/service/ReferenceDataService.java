package org.example.oms.service;

import java.util.Collection;
import java.util.List;

import org.example.oms.model.Instrument;
import org.example.oms.repository.AccountRepository;
import org.example.oms.repository.InstrumentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

/**
 * Whether an instrument or an account is known and active (SPEC-0102). Exact, case-sensitive match;
 * a null or blank value is never known.
 */
@Service
@RequiredArgsConstructor
public class ReferenceDataService {

    private final InstrumentRepository instrumentRepository;
    private final AccountRepository accountRepository;

    @Transactional(readOnly = true)
    public boolean isActiveInstrument(String symbol) {
        return symbol != null && !symbol.isBlank() && instrumentRepository.existsBySymbolAndActiveTrue(symbol);
    }

    /** The active instruments among the given symbols, sorted by symbol (SPEC-0123); exact match. */
    @Transactional(readOnly = true)
    public List<Instrument> activeInstruments(Collection<String> symbols) {
        return symbols == null || symbols.isEmpty()
                ? List.of()
                : instrumentRepository.findBySymbolInAndActiveTrueOrderBySymbol(symbols);
    }

    @Transactional(readOnly = true)
    public boolean isActiveAccount(String account) {
        return account != null && !account.isBlank() && accountRepository.existsByAccountIdAndActiveTrue(account);
    }
}
