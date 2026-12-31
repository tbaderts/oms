package org.omslab.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.core.replay.StoredEvent;
import org.omslab.core.replay.StoredEventDecoder;
import org.omslab.core.service.eventlog.UnsupportedEventSchemaVersionException;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Golden-file fixtures of stored event JSON, locked against the current model (SPEC-0024, SPEC-0111).
 * Each fixture is an {@code order_events} row: legacy rows without {@code schema_version} (read as
 * version 1) and one stamped version 1. They decode through
 * {@link StoredEventDecoder}, which delegates to the production {@code OrderSnapshotCodec}. A
 * failure here means the model moved away from history: add an upcast step to
 * {@code SnapshotUpcasters}, not a change to a fixture.
 */
class OrderEventSchemaVersionTest {

    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/order-events");

    static final List<String> EXPECTED_FIXTURES = List.of(
            "legacy-create-event.json",
            "legacy-execution-event.json",
            "legacy-hibernate-epoch-instants-event.json",
            "v1-fill-event.json");

    private final StoredEventDecoder decoder = new StoredEventDecoder();

    /** Every committed fixture, by file name. */
    static Stream<Named<Path>> fixtures() throws IOException {
        List<Named<Path>> fixtures;
        try (Stream<Path> files = Files.list(FIXTURES)) {
            fixtures = files
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .map(p -> Named.of(p.getFileName().toString(), p))
                    .toList();
        }
        List<String> names = fixtures.stream().map(f -> f.getPayload().getFileName().toString()).toList();
        assertTrue(names.containsAll(EXPECTED_FIXTURES), "the golden fixtures are missing from " + FIXTURES + ": " + names);
        return fixtures.stream();
    }

    static JsonNode row(Path fixture) throws IOException {
        return JSON.readTree(Files.readString(fixture));
    }

    static JsonNode row(String fixture) throws IOException {
        return row(FIXTURES.resolve(fixture));
    }

    /** SPEC-0111 AC-8: each fixture decodes to the current model through the production decoder. */
    @ParameterizedTest
    @MethodSource("fixtures")
    void decodesEachFixtureThroughTheProductionDecoder(Path fixture) throws IOException {
        JsonNode row = row(fixture);

        StoredEvent event = decoder.decodeRow(row);

        assertEquals(row.get("order_id").asString(), event.orderId());
        assertEquals(row.get("version").asLong(), event.version());

        Command command = event.command();
        assertNotNull(command, "the stored command decodes");
        String type = row.get("command").get("type").asString();
        assertEquals(type, command.getType());
        Class<? extends Command> expected =
                type.equals("ExecutionCreateCmd") ? ExecutionCreateCmd.class : OrderCreateCmd.class;
        assertTrue(expected.isInstance(command), "decodes to " + expected.getSimpleName() + ", was " + command.getClass());
        if (command instanceof ExecutionCreateCmd fill) {
            assertEquals(event.orderId(), fill.getExecution().getOrderId(), "the fill names the fixture's order");
        }

        Order snapshot = event.snapshot();
        assertEquals(event.orderId(), snapshot.getOrderId(), "the snapshot is the fixture's order");
        assertEquals(row.get("order_snapshot").get("state").asString(), snapshot.getState().name());
        assertEquals(0, row.get("order_snapshot").get("cumQty").decimalValue().compareTo(snapshot.getCumQty()));
        if (row.get("order_snapshot").has("version")) {
            assertEquals(event.version(), snapshot.getVersion(), "a snapshot's version is its event's");
        }
    }

    /**
     * SPEC-0111 AC-8, and the point of the fixtures (architecture review finding 8): no field of a
     * stored row is lost on read. Every field the fixture holds must come back, with its value, when
     * the decoded command and snapshot are encoded again. A field the model renamed or dropped fails
     * here, where the generated models' ignore-unknown would otherwise lose it silently.
     */
    @ParameterizedTest
    @MethodSource("fixtures")
    void fixtureLosesNoFieldOnRead(Path fixture) throws IOException {
        JsonNode row = row(fixture);

        StoredEvent event = decoder.decodeRow(row);

        List<String> lost = new ArrayList<>();
        collectLost("command", row.get("command"), JSON.valueToTree(event.command()), lost);
        collectLost("order_snapshot", row.get("order_snapshot"), JSON.valueToTree(event.snapshot()), lost);
        assertTrue(lost.isEmpty(), fixture.getFileName() + " loses fields on read: " + lost);
    }

    /** A row without schema_version is legacy and read as version 1. */
    @Test
    void legacyFixturesReadAsVersionOne() throws IOException {
        for (String fixture : List.of("legacy-create-event.json", "legacy-execution-event.json",
                "legacy-hibernate-epoch-instants-event.json")) {
            JsonNode row = row(fixture);
            assertFalse(row.has("schema_version"), fixture + " is legacy: it has no schema_version");

            StoredEvent event = decoder.decodeRow(row);

            assertTrue(event.legacy(), fixture + ": a row without schema_version is legacy");
            assertEquals(1, event.schemaVersion(), fixture + ": a legacy row is schema version 1");
        }
    }

    /** The stamped fixture is read as its version, not as legacy, and exactly as stored. */
    @Test
    void aStampedFixtureReadsAsItsVersion() throws IOException {
        JsonNode row = row("v1-fill-event.json");

        StoredEvent event = decoder.decodeRow(row);

        assertFalse(event.legacy());
        assertEquals(1, event.schemaVersion());
        assertEquals(row.get("order_snapshot").get("version").asLong(), event.snapshot().getVersion());
    }

    /**
     * A v1 snapshot as Hibernate wrote it before SPEC-0111 (instants as epoch-second decimals with
     * nanoseconds) is decoded with every instant kept to the nanosecond.
     */
    @Test
    void hibernateWrittenInstantsAreRead() throws IOException {
        JsonNode row = row("legacy-hibernate-epoch-instants-event.json");

        Order snapshot = decoder.decodeRow(row).snapshot();

        assertEquals(java.time.Instant.parse("2026-12-05T07:37:58.761277399Z"), snapshot.getTransactTime());
        assertEquals(java.time.Instant.parse("2026-12-05T07:37:55.102345678Z"), snapshot.getOrderReceivedTime());
        assertEquals(new java.math.BigDecimal("170.083333"), snapshot.getAvgPx());
    }

    /** Every field of {@code recorded} that is absent or different in {@code read}, by path. */
    static void collectLost(String path, JsonNode recorded, JsonNode read, List<String> lost) {
        if (recorded == null || recorded.isNull()) {
            return;
        }
        if (read == null || read.isNull() || read.isMissingNode()) {
            lost.add(path + " (missing)");
            return;
        }
        if (recorded.isObject()) {
            for (String field : recorded.propertyNames()) {
                collectLost(path + "." + field, recorded.get(field), read.get(field), lost);
            }
        } else if (recorded.isNumber() && read.isNumber()) {
            if (recorded.decimalValue().compareTo(read.decimalValue()) != 0) {
                lost.add(path + " (" + recorded + " read as " + read + ")");
            }
        } else if (!recorded.equals(read) && !sameInstant(recorded, read)) {
            lost.add(path + " (" + recorded + " read as " + read + ")");
        }
    }

    /** Two instants, each as ISO text or as epoch seconds with a fraction (how Hibernate wrote them before SPEC-0111). */
    private static boolean sameInstant(JsonNode a, JsonNode b) {
        java.time.Instant left = instant(a);
        return left != null && left.equals(instant(b));
    }

    static java.time.Instant instant(JsonNode node) {
        try {
            if (node.isNumber()) {
                java.math.BigDecimal seconds = node.decimalValue();
                long whole = seconds.longValue();
                return java.time.Instant.ofEpochSecond(whole, seconds.subtract(java.math.BigDecimal.valueOf(whole)).movePointRight(9).longValue());
            }
            return node.isString() ? java.time.Instant.parse(node.asString()) : null;
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** A row stamped with the current version decodes as that version, not as legacy. */
    @Test
    void readsStampedRowAsItsVersion() throws IOException {
        JsonNode row = row("legacy-create-event.json");
        ((ObjectNode) row).put("schema_version", OrderEventSchemaVersion.CURRENT);

        StoredEvent event = decoder.decodeRow(row);

        assertFalse(event.legacy());
        assertEquals(OrderEventSchemaVersion.CURRENT, event.schemaVersion());
    }

    /** A row from a newer build cannot be read by this one: refused, never half-decoded. */
    @Test
    void refusesRowsFromANewerSchemaVersion() throws IOException {
        JsonNode row = row("legacy-create-event.json");
        ((ObjectNode) row).put("schema_version", OrderEventSchemaVersion.CURRENT + 1);

        assertThrows(UnsupportedEventSchemaVersionException.class, () -> decoder.decodeRow(row));
    }

    /** The constants holder is the single source of the current version. */
    @Test
    void currentSchemaVersionIsOne() {
        assertEquals(1, OrderEventSchemaVersion.CURRENT);
    }
}
