package org.example.oms.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Checks the limits on a pooled session's waits at start-up (SPEC-0136): how long it waits for a
 * lock, how long one statement may run, how long it may sit idle inside a transaction, and how long
 * a caller waits for a connection. The session limits are sent to PostgreSQL when a connection is
 * opened (see {@code spring.datasource.hikari.data-source-properties.options}).
 *
 * <p>Three things are refused, each naming the settings and their values:
 * <ul>
 *   <li>an {@code options} parameter in the database URL, or in Liquibase's own URL when one is
 *       set. The driver takes a URL parameter before the pool's property of the same name, so the
 *       session limits would silently not apply;</li>
 *   <li>an idle limit that is not above the outbox drain timeout. {@code OutboxRelay} awaits the
 *       broker inside the transaction that claimed the rows, so PostgreSQL would end the relay's
 *       session during a slow drain, and the batch would be published again;</li>
 *   <li>a lock limit that is not below the statement limit. A lock wait would then end as a
 *       cancelled statement instead of a lock timeout, and only the lock timeout is retried as a
 *       concurrency failure.</li>
 * </ul>
 * A limit of 0 switches that limit off and is logged as a warning; for the connection timeout it
 * makes a caller wait for a connection without end.
 *
 * <p>The first rule is a floor, not the whole of the relay's idle time: after the drain the relay
 * dead-letters each failed row with a send of up to ten seconds before its next statement. The
 * default idle limit leaves thirty seconds above the drain timeout for that.
 */
@Slf4j
@Component
public class DatabaseTimeoutGuard implements InitializingBean {

    static final String LOCK_TIMEOUT = "oms.database.lock-timeout-ms";
    static final String STATEMENT_TIMEOUT = "oms.database.statement-timeout-ms";
    static final String IDLE_IN_TRANSACTION_TIMEOUT = "oms.database.idle-in-transaction-timeout-ms";
    static final String CONNECTION_TIMEOUT = "oms.database.connection-timeout-ms";
    static final String DRAIN_TIMEOUT = "kafka.outbox.drain-timeout-ms";

    static final String DATASOURCE_URL = "spring.datasource.url";
    /** Liquibase's own URL, when a deployment sets one; {@link MigrationConnection} appends its options to it. */
    static final String MIGRATION_URL = "spring.liquibase.url";

    private static final String RELAY_ENABLED = "kafka.enabled";
    private static final java.util.regex.Pattern OPTIONS_IN_URL = java.util.regex.Pattern.compile("[?&]options=");
    private static final long DEFAULT_DRAIN_TIMEOUT_MS = 30_000;

    private final Environment environment;

    public DatabaseTimeoutGuard(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        long lock = limit(LOCK_TIMEOUT);
        long statement = limit(STATEMENT_TIMEOUT);
        long idle = limit(IDLE_IN_TRANSACTION_TIMEOUT);
        long connection = limit(CONNECTION_TIMEOUT);

        for (String urlProperty : new String[] {DATASOURCE_URL, MIGRATION_URL}) {
            if (OPTIONS_IN_URL.matcher(environment.getProperty(urlProperty, "")).find()) {
                throw new IllegalStateException(urlProperty + " carries an \"options\" parameter. It would replace"
                        + " the session limits oms-core sends when it opens a connection (" + LOCK_TIMEOUT + ", "
                        + STATEMENT_TIMEOUT + ", " + IDLE_IN_TRANSACTION_TIMEOUT + "). Remove it from the URL.");
            }
        }
        if (lock > 0 && statement > 0 && lock >= statement) {
            throw new IllegalStateException(LOCK_TIMEOUT + " (" + lock + " ms) must be below " + STATEMENT_TIMEOUT
                    + " (" + statement + " ms): a lock wait has to end as a lock timeout, which is retried, not as a"
                    + " cancelled statement. Set DB_LOCK_TIMEOUT_MS or DB_STATEMENT_TIMEOUT_MS.");
        }
        if (relayRuns() && idle > 0) {
            long drain = environment.getProperty(DRAIN_TIMEOUT, Long.class, DEFAULT_DRAIN_TIMEOUT_MS);
            if (idle <= drain) {
                throw new IllegalStateException(IDLE_IN_TRANSACTION_TIMEOUT + " (" + idle + " ms) must be above "
                        + DRAIN_TIMEOUT + " (" + drain + " ms): the outbox relay awaits the broker inside its"
                        + " transaction, and PostgreSQL would end its session during a slow drain. Set"
                        + " DB_IDLE_IN_TRANSACTION_TIMEOUT_MS or OUTBOX_DRAIN_TIMEOUT_MS.");
            }
        }

        log.info("Database waits are bounded: lock {} ms, statement {} ms, idle in transaction {} ms, connection {} ms",
                lock, statement, idle, connection);
        warnWhenOff(LOCK_TIMEOUT, lock);
        warnWhenOff(STATEMENT_TIMEOUT, statement);
        warnWhenOff(IDLE_IN_TRANSACTION_TIMEOUT, idle);
        // The pool reads 0 as "wait without end".
        warnWhenOff(CONNECTION_TIMEOUT, connection);
    }

    private boolean relayRuns() {
        return environment.getProperty(RELAY_ENABLED, Boolean.class, false);
    }

    private long limit(String name) {
        Long value = environment.getProperty(name, Long.class);
        if (value == null || value < 0) {
            throw new IllegalStateException(name + " must be a number of milliseconds, 0 or more, but is " + value + ".");
        }
        return value;
    }

    private static void warnWhenOff(String name, long value) {
        if (value == 0) {
            log.warn("{} is 0: this wait for the database has no bound", name);
        }
    }
}
