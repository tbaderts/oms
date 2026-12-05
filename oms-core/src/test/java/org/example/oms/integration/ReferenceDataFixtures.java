package org.example.oms.integration;

import java.math.BigDecimal;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Test set-up for instrument and account reference data (SPEC-0102) and pre-trade limits (SPEC-0103).
 * For values a static seed cannot cover, such as accounts unique to one test run.
 */
public final class ReferenceDataFixtures {

    private ReferenceDataFixtures() {
    }

    /**
     * Registers an active account, if it is not there yet, with the seed's default USD limits
     * (SPEC-0103), so a test that only needs a known account is not refused for having no limits.
     */
    public static String activeAccount(JdbcTemplate jdbc, String accountId) {
        insertAccount(jdbc, accountId);
        jdbc.update("insert into account_limit (account, max_order_qty, max_order_notional, max_open_exposure, currency)"
                + " values (?, 10000000, 1000000000, 10000000000000, 'USD') on conflict do nothing", accountId);
        return accountId;
    }

    /** Registers an active account with these limits, replacing any it had (SPEC-0103). */
    public static String accountWithLimits(JdbcTemplate jdbc, String accountId, BigDecimal maxOrderQty,
            BigDecimal maxOrderNotional, BigDecimal maxOpenExposure, String currency) {
        insertAccount(jdbc, accountId);
        jdbc.update("insert into account_limit (account, max_order_qty, max_order_notional, max_open_exposure, currency)"
                        + " values (?, ?, ?, ?, ?) on conflict (account) do update set max_order_qty = excluded.max_order_qty,"
                        + " max_order_notional = excluded.max_order_notional, max_open_exposure = excluded.max_open_exposure,"
                        + " currency = excluded.currency",
                accountId, maxOrderQty, maxOrderNotional, maxOpenExposure, currency);
        return accountId;
    }

    /** Registers an active account without any limit row (SPEC-0103 AC-7). */
    public static String accountWithoutLimits(JdbcTemplate jdbc, String accountId) {
        insertAccount(jdbc, accountId);
        jdbc.update("delete from account_limit where account = ?", accountId);
        return accountId;
    }

    private static void insertAccount(JdbcTemplate jdbc, String accountId) {
        jdbc.update("insert into account (account_id, name, active) values (?, 'test run', true) on conflict do nothing",
                accountId);
    }
}
