package org.example.oms.replay;

import org.example.common.model.Order;
import org.example.common.model.cmd.Command;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
import org.example.oms.service.eventlog.SnapshotUpcasters;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the stored command and snapshot JSON of an {@code order_events} row under the upcasting
 * rule (SPEC-0024, SPEC-0111, documented in oms-knowledge-base/architecture/concepts/state-store.md):
 *
 * <ul>
 *   <li>a row without {@code schema_version} was written before the column existed and is version
 *       1;
 *   <li>a row of an older version is brought to the current version by the upcast steps registered
 *       in {@link SnapshotUpcasters}, one per version, applied in order to the snapshot JSON before
 *       it is decoded. The steps are the identity on the command;
 *   <li>a row of a newer version than this build knows is refused: decoding it with an older model
 *       would drop what the newer one added.
 * </ul>
 *
 * <p>The snapshot is decoded by the production {@link OrderSnapshotCodec}, so the golden-fixture
 * test, the replay harness and every production reader apply the same rule; there is no second copy.
 */
public final class StoredEventDecoder {

    private static final OrderSnapshotCodec PRODUCTION = new OrderSnapshotCodec();

    private final ObjectMapper json;
    private final OrderSnapshotCodec codec;

    public StoredEventDecoder() {
        this(PRODUCTION);
    }

    /** A decoder whose snapshots go through the given codec, e.g. one with a test-only step. */
    public StoredEventDecoder(OrderSnapshotCodec codec) {
        this.json = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
        this.codec = codec;
    }

    /** The schema version a row is read as by the production rule: its stored value, or 1 when it has none. */
    public static int effectiveVersion(Integer stored) {
        return PRODUCTION.effectiveVersion(stored);
    }

    /** Decodes one row from its columns, as read from the database. */
    public StoredEvent decode(
            long id,
            String orderId,
            long version,
            String event,
            String resultingState,
            Integer schemaVersion,
            String transactionJson,
            String snapshotJson) {
        int readAs = codec.effectiveVersion(schemaVersion);
        Command command = transactionJson == null ? null : json.readValue(transactionJson, Command.class);
        Order order = codec.decode(snapshotJson, schemaVersion, version, orderId);
        return new StoredEvent(id, orderId, version, event, resultingState, readAs, schemaVersion == null, command, order);
    }

    /**
     * Decodes one row in the golden-fixture shape: an object keyed by column name, with
     * {@code transaction} and {@code order_snapshot} as nested JSON.
     */
    public StoredEvent decodeRow(JsonNode row) {
        return decode(
                row.path("id").asLong(0),
                text(row, "order_id"),
                row.path("version").asLong(),
                text(row, "event"),
                text(row, "resulting_state"),
                row.hasNonNull("schema_version") ? row.get("schema_version").asInt() : null,
                isNull(row.get("transaction")) ? null : row.get("transaction").toString(),
                isNull(row.get("order_snapshot")) ? null : row.get("order_snapshot").toString());
    }

    private static boolean isNull(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode();
    }

    private static String text(JsonNode row, String field) {
        return row.hasNonNull(field) ? row.get(field).asString() : null;
    }
}
