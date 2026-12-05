package org.example.oms.service.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Named;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * SPEC-0111 AC-8: the recipe for a non-additive change of {@code Order}. A test-only step (2 → 3)
 * renames a field and changes the JSON type of another; registered after the production steps, it
 * brings every golden fixture to version 3 with the renamed value under its new name and type and no
 * value lost. A later ticket that renames or retypes a field writes its step and a test like this.
 */
class SnapshotUpcastRecipeTest {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private static final Path FIXTURES = Path.of("src/test/resources/fixtures/order-events");

    /** Test only: {@code clOrdId} becomes {@code clientOrderId}; {@code transactTime} (ISO text or epoch seconds) an epoch-millis integer. */
    static final class RenameClOrdIdRetypeTransactTimeStep implements SnapshotUpcastStep {

        @Override
        public int fromVersion() {
            return 2;
        }

        @Override
        public ObjectNode apply(ObjectNode snapshot, long eventVersion) {
            JsonNode clOrdId = snapshot.remove("clOrdId");
            if (clOrdId != null) {
                snapshot.set("clientOrderId", clOrdId);
            }
            JsonNode transactTime = snapshot.get("transactTime");
            if (transactTime != null && !transactTime.isNull()) {
                snapshot.put("transactTime", instant(transactTime).toEpochMilli());
            }
            return snapshot;
        }
    }

    /** An instant stored as ISO text, or as epoch seconds with a fraction (Hibernate's form before SPEC-0111). */
    static Instant instant(JsonNode node) {
        if (node.isNumber()) {
            java.math.BigDecimal seconds = node.decimalValue();
            long whole = seconds.longValue();
            return Instant.ofEpochSecond(whole, seconds.subtract(java.math.BigDecimal.valueOf(whole)).movePointRight(9).longValue());
        }
        return Instant.parse(node.asString());
    }

    private final OrderSnapshotCodec codec = OrderSnapshotCodec.withChain(new SnapshotUpcastChain(
            Stream.concat(SnapshotUpcasters.STEPS.stream(), Stream.of(new RenameClOrdIdRetypeTransactTimeStep())).toList(),
            3));

    static Stream<Named<Path>> fixtures() throws IOException {
        try (Stream<Path> files = Files.list(FIXTURES)) {
            List<Named<Path>> fixtures = files
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .map(p -> Named.of(p.getFileName().toString(), p))
                    .toList();
            assertEquals(5, fixtures.size(), "the five golden fixtures: " + fixtures);
            return fixtures.stream();
        }
    }

    @ParameterizedTest
    @MethodSource("fixtures")
    void renameAndRetypeKeepEveryValue(Path fixture) throws IOException {
        JsonNode row = JSON.readTree(Files.readString(fixture));
        ObjectNode stored = (ObjectNode) row.get("order_snapshot");
        Integer schemaVersion = row.hasNonNull("schema_version") ? row.get("schema_version").asInt() : null;
        long version = row.get("version").asLong();

        ObjectNode upcast = codec.upcast(stored, schemaVersion, version);

        assertEquals(3, codec.currentVersion());
        assertEquals(stored.get("clOrdId"), upcast.get("clientOrderId"), "the renamed value is under its new name");
        assertFalse(upcast.has("clOrdId"), "the old name is gone");
        if (stored.has("transactTime")) {
            JsonNode transactTime = upcast.get("transactTime");
            assertTrue(transactTime.isNumber(), "the retyped value is a JSON number: " + transactTime);
            assertTrue(transactTime.isIntegralNumber(), "epoch millis: " + transactTime);
            assertEquals(instant(stored.get("transactTime")).toEpochMilli(), transactTime.asLong());
        }
        assertEquals(version, upcast.get("txNr").asLong(), "the v1 → v2 step ran first where the row needed it");

        List<String> lost = new ArrayList<>();
        for (String field : stored.propertyNames()) {
            if (field.equals("clOrdId") || field.equals("transactTime") || field.equals("txNr")) {
                continue;
            }
            JsonNode before = stored.get(field);
            JsonNode after = upcast.get(field);
            boolean same = after != null && (before.isNumber() && after.isNumber()
                    ? before.decimalValue().compareTo(after.decimalValue()) == 0
                    : before.equals(after));
            if (!same) {
                lost.add(field + " (" + before + " became " + after + ")");
            }
        }
        assertTrue(lost.isEmpty(), fixture.getFileName() + " loses values: " + lost);
        assertTrue(stored.has("clOrdId"), "the stored JSON is not changed");
    }
}
