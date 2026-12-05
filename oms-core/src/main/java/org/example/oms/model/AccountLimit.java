package org.example.oms.model;

import java.math.BigDecimal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * An account's pre-trade limits (SPEC-0103): the largest order quantity, the largest order notional
 * and the largest open exposure it may have, the two amounts in {@code currency}. Reference data:
 * seeded and changed by Liquibase changelogs only, read by the limit rules of order creation. An
 * account without a row is refused.
 */
@Entity
@Table(name = "account_limit")
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AccountLimit {

    @Id
    @Column(name = "account")
    private String account;

    @Column(name = "max_order_qty", nullable = false)
    private BigDecimal maxOrderQty;

    @Column(name = "max_order_notional", nullable = false)
    private BigDecimal maxOrderNotional;

    @Column(name = "max_open_exposure", nullable = false)
    private BigDecimal maxOpenExposure;

    @Column(name = "currency", nullable = false)
    private String currency;
}
