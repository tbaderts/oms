package org.example.oms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * An instrument an order may be created for (SPEC-0102), keyed by {@code symbol}. Reference data:
 * seeded and changed by Liquibase changelogs only, read by the {@code instrument-known} order rule.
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
