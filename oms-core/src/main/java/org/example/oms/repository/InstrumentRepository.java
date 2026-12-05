package org.example.oms.repository;

import org.example.oms.model.Instrument;
import org.springframework.data.jpa.repository.JpaRepository;

/** Instrument reference data (SPEC-0102), read-only to the application. */
public interface InstrumentRepository extends JpaRepository<Instrument, String> {

    boolean existsBySymbolAndActiveTrue(String symbol);
}
