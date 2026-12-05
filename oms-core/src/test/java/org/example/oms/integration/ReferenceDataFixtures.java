package org.example.oms.integration;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Test set-up for instrument and account reference data (SPEC-0102). For values a static seed cannot
 * cover, such as accounts unique to one test run.
 */
public final class ReferenceDataFixtures {

    private ReferenceDataFixtures() {
    }

    /** Registers an active account, if it is not there yet. */
    public static String activeAccount(JdbcTemplate jdbc, String accountId) {
        jdbc.update("insert into account (account_id, name, active) values (?, 'test run', true) on conflict do nothing",
                accountId);
        return accountId;
    }
}
