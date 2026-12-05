package org.example.oms.service.eventlog;

import org.example.common.model.Order;
import org.example.oms.model.OrderEvent;
import org.example.oms.model.OrderEventSchemaVersion;
import org.springframework.stereotype.Component;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The production decoder and the only encoder of {@code order_events.order_snapshot} (SPEC-0111).
 *
 * <p>Every reader of a stored snapshot decodes it here: the stored JSON is brought from the row's
 * schema version to {@link OrderEventSchemaVersion#CURRENT} by the steps in
 * {@link SnapshotUpcasters#STEPS} before it becomes an {@link Order}. A row of a newer version is
 * refused before it is parsed. The stored row itself is never changed: upcasting happens on read.
 *
 * <p>The codec owns its Jackson 3 mapper, so encoding and decoding do not depend on web
 * serialisation settings. Untyped decimals are read as {@code BigDecimal}, so a tree that is upcast
 * keeps every digit and scale of a price or quantity.
 */
@Component
public class OrderSnapshotCodec {

    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private final SnapshotUpcastChain chain;

    /** The production chain; a broken one fails here, so the application context does not start. */
    public OrderSnapshotCodec() {
        this(new SnapshotUpcastChain(SnapshotUpcasters.STEPS, OrderEventSchemaVersion.CURRENT));
    }

    private OrderSnapshotCodec(SnapshotUpcastChain chain) {
        this.chain = chain;
    }

    /** A codec over another chain, for tests that prove a step. */
    public static OrderSnapshotCodec withChain(SnapshotUpcastChain chain) {
        return new OrderSnapshotCodec(chain);
    }

    /** The newest schema version this codec reads and the one it writes. */
    public int currentVersion() {
        return chain.current();
    }

    /** The schema version a row is read as: its stored value, or 1 when it has none. */
    public int effectiveVersion(Integer schemaVersion) {
        return chain.effectiveVersion(schemaVersion);
    }

    /**
     * Decodes an event's stored snapshot at its row's schema version.
     *
     * @return the order at {@link #currentVersion()}, or null when the event stored no snapshot
     * @throws UnsupportedEventSchemaVersionException when the row is newer than this build reads
     */
    public Order decode(OrderEvent event) {
        return decode(event.getOrderSnapshot(), event.getSchemaVersion(), event.getVersion(), event.getOrderId());
    }

    /**
     * Decodes one stored snapshot.
     *
     * @param snapshotJson the stored {@code order_snapshot} JSON, or null
     * @param schemaVersion the row's {@code schema_version}, null on rows written before the column
     * @param eventVersion the row's {@code version}
     * @param orderId the row's order, named in a refusal
     * @return the order at {@link #currentVersion()}, or null when nothing was stored
     * @throws UnsupportedEventSchemaVersionException when the row is newer than this build reads
     */
    public Order decode(String snapshotJson, Integer schemaVersion, long eventVersion, String orderId) {
        int readAs = readAs(schemaVersion, eventVersion, orderId);
        if (snapshotJson == null) {
            return null;
        }
        if (readAs == chain.current()) {
            return json.readValue(snapshotJson, Order.class);
        }
        JsonNode tree = json.readTree(snapshotJson);
        if (tree == null || tree.isNull() || tree.isMissingNode()) {
            return null;
        }
        return json.treeToValue(upcast(tree, schemaVersion, eventVersion), Order.class);
    }

    /**
     * The stored snapshot brought to {@link #currentVersion()}, without decoding it into an
     * {@link Order}. The argument is not changed.
     */
    public ObjectNode upcast(JsonNode snapshot, Integer schemaVersion, long eventVersion) {
        if (!snapshot.isObject()) {
            throw new IllegalStateException("A stored order snapshot must be a JSON object, was " + snapshot.getNodeType());
        }
        return chain.upcast(((ObjectNode) snapshot).deepCopy(), schemaVersion, eventVersion);
    }

    /** The JSON stored for an order snapshot, at {@link #currentVersion()}. */
    public String encode(Order order) {
        return json.writeValueAsString(order);
    }

    private int readAs(Integer schemaVersion, long eventVersion, String orderId) {
        try {
            return chain.effectiveVersion(schemaVersion);
        } catch (UnsupportedEventSchemaVersionException e) {
            throw new UnsupportedEventSchemaVersionException(
                    "order_events row for order " + orderId + " version " + eventVersion,
                    e.storedVersion(), e.currentVersion());
        }
    }
}
