package org.example.oms.testsupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** What {@link SourceMeters} reads as a meter registration (SPEC-0133 AC-6). */
class SourceMetersTest {

    private static final Path FIXTURES = Path.of("src", "test", "resources", "fixtures", "meters");

    @Test
    void parsesRegistrationForms() {
        assertEquals(Set.of(
                        "oms_fixture_builder",
                        "oms_fixture_multi_line",
                        "oms_fixture_shorthand",
                        "simulator_fixture_helper",
                        "kafka_dead_letters_fixture",
                        "oms_fixture_observed_process",
                        "oms_fixture_timed",
                        "oms_fixture_constant"),
                new SourceMeters(List.of(FIXTURES)).names());
    }

    @Test
    void readsTheRealModules() {
        Set<String> names = SourceMeters.ofRepository().names();

        // one per module the scan covers
        for (String expected : List.of("oms_order_events", "oms_streaming_subscriber_overflow", "simulator_acks",
                "oms_price_requests", "kafka_dead_letters", "oms_order_time_to_ack", "oms_pipeline")) {
            assertTrue(names.contains(expected), expected + " in " + names);
        }
    }
}
