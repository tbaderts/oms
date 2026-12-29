package org.omslab.core.repository;

import java.util.Collection;
import java.util.List;

import org.omslab.core.model.Instrument;
import org.springframework.data.jpa.repository.JpaRepository;

/** Instrument reference data (SPEC-0102), read only here; {@code InstrumentSync} writes it (SPEC-0182). */
public interface InstrumentRepository extends JpaRepository<Instrument, String> {

    boolean existsBySymbolAndActiveTrue(String symbol);

    /** The active instruments among the given symbols, sorted by symbol (SPEC-0123). */
    List<Instrument> findBySymbolInAndActiveTrueOrderBySymbol(Collection<String> symbols);
}
