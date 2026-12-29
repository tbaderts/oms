package org.omslab.core.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * An instrument an order may be created for (SPEC-0102), keyed by {@code symbol}. Reference data:
 * seeded by Liquibase changelogs, kept in step with the price service's listing by
 * {@code InstrumentSync} (SPEC-0182), read by the {@code instrument-known} order rule. The sync's own
 * columns {@code listed} and {@code delisted_at} are left out: only its SQL uses them.
 */
@Entity
@Table(name = "instrument")
@NoArgsConstructor
@AllArgsConstructor
@Getter
public class Instrument {

    @Id
    @Column(name = "symbol")
    private String symbol;

    @Column(name = "name")
    private String name;

    /** An inactive instrument is refused like an unknown one. */
    @Column(name = "active", nullable = false)
    private boolean active;
}
