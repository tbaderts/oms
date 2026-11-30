package org.example.oms.config;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Refuses to start a query instance (profile {@code query}, SPEC-0021) whose settings contradict
 * what the profile is for: reading a replica without ever writing to it.
 *
 * <p>application-query.yml switches the write side off, but an environment variable such as
 * {@code KAFKA_ENABLED=true} from {@code oms-core/.env} binds directly and outranks it. Such an
 * instance would quietly consume commands or migrate the replica; this guard makes it fail at
 * start-up instead, naming the setting.
 */
@Component
@Profile("query")
@Slf4j
public class QueryProfileGuard implements InitializingBean {

    /** A setting, the value the query profile needs, and its default when unset. */
    private record Required(String name, boolean value, boolean defaultValue) {}

    private static final List<Required> REQUIRED = List.of(
            new Required("kafka.enabled", false, false),
            new Required("spring.liquibase.enabled", false, true),
            new Required("oms.replica.enabled", false, false),
            new Required("oms.end-of-day.enabled", false, true),
            new Required("spring.datasource.hikari.read-only", true, false));

    private static final String INIT_SQL = "spring.datasource.hikari.connection-init-sql";

    private final Environment environment;

    public QueryProfileGuard(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> violations = violations(environment);
        if (!violations.isEmpty()) {
            throw new IllegalStateException(
                    "The query profile is read-only, but these settings contradict it: " + violations);
        }
        log.info("[query] read-only query profile: no Kafka, no Liquibase, no scheduled jobs, read-only datasource");
    }

    /** Each contradicting setting as {@code name=value (needs x)}; empty when the profile holds. */
    static List<String> violations(Environment environment) {
        List<String> violations = new ArrayList<>();
        for (Required required : REQUIRED) {
            boolean actual = environment.getProperty(required.name(), Boolean.class, required.defaultValue());
            if (actual != required.value()) {
                violations.add(required.name() + "=" + actual + " (needs " + required.value() + ")");
            }
        }
        // hikari.read-only makes only transactions read-only in pgjdbc; this makes the whole session so.
        String initSql = environment.getProperty(INIT_SQL, "");
        if (!initSql.toUpperCase(java.util.Locale.ROOT).contains("READ ONLY")) {
            violations.add(INIT_SQL + "=" + initSql + " (needs a read-only session, e.g. "
                    + "SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY)");
        }
        return violations;
    }
}
