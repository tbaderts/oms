package org.example.oms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * An account an order may be created for (SPEC-0102). Reference data: seeded and changed by Liquibase
 * changelogs only, read by the {@code account-known} order rule.
 */
@Entity
@Table(name = "account")
@NoArgsConstructor
@Getter
public class Account {

    @Id
    @Column(name = "account_id")
    private String accountId;

    @Column(name = "name")
    private String name;

    /** An inactive account is refused like an unknown one. */
    @Column(name = "active", nullable = false)
    private boolean active;
}
