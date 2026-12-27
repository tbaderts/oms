package org.example.oms.testsupport;

import static org.mockito.Mockito.mock;

import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.example.kafka.errors.DeadLetterMetrics;
import org.example.oms.health.ReplicationHealthIndicator;
import org.example.oms.health.ReplicationLagMetrics;
import org.example.oms.service.calendar.TradingCalendarTestMeters;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * The metric names, as Mimir has them ({@code .} and {@code -} become {@code _}), that a dashboard or
 * an alert rule may query (SPEC-0038, SPEC-0100): every meter of a booted oms-core, plus the meters a
 * booted test context does not have yet because they are registered lazily or in another profile:
 * the query profile's replication lag, the dead-letter counters (first dead letter) and the
 * unknown-venue counter (first order on a venue without a calendar).
 */
public final class KnownMeters {

    private KnownMeters() {
    }

    public static Set<String> of(MeterRegistry live) {
        Set<String> names = names(live);
        names.addAll(names(lazyAndOtherProfiles()));
        return names;
    }

    /**
     * What a dashboard or alert rule may query across the stack (SPEC-0133): {@link #of} plus the
     * meters the other OMS services register ({@link SourceMeters}) and the Kafka and Postgres
     * exporter metrics ({@link ExporterMetrics}).
     */
    public static Set<String> ofStack(MeterRegistry live) {
        Set<String> names = of(live);
        names.addAll(SourceMeters.ofRepository().names());
        names.addAll(ExporterMetrics.NAMES);
        return names;
    }

    private static MeterRegistry lazyAndOtherProfiles() {
        MeterRegistry registry = new SimpleMeterRegistry();
        new ReplicationLagMetrics(mock(ReplicationHealthIndicator.class)).bindTo(registry);
        DeadLetterMetrics deadLetters = new DeadLetterMetrics(registry, "oms-core");
        deadLetters.deadLettered("commands", "consumer", new IllegalStateException("known meters"));
        deadLetters.deadLetterFailed("commands");
        TradingCalendarTestMeters.bindTo(registry);
        return registry;
    }

    private static Set<String> names(MeterRegistry registry) {
        return registry.getMeters().stream()
                .map(Meter::getId)
                .map(id -> id.getName().replace('.', '_').replace('-', '_'))
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
