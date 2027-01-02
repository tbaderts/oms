package org.omslab.core.repository;

import java.util.List;
import java.util.Optional;

import org.omslab.core.model.OrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface OrderEventRepository extends JpaRepository<OrderEvent, Long> {

    /** The order's latest event of this kind, e.g. a client order's pending replace request (SPEC-0023). */
    Optional<OrderEvent> findTopByOrderIdAndEventOrderByVersionDesc(String orderId, org.omslab.core.model.Event event);

    List<OrderEvent> findByOrderIdOrderByVersionAsc(String orderId);

    /** What the outbox relay needs of an event: its key and its stored snapshot, not decoded. */
    interface StoredSnapshot {
        String getOrderId();

        long getVersion();

        Integer getSchemaVersion();

        String getOrderSnapshot();
    }

    /**
     * The snapshots of the events these keys name, for a batch of pointer outbox rows (SPEC-0142):
     * element i of both arrays forms one key. A key without an event has none in the result.
     *
     * <p>Not the entity: mapping it reads the command and the enums too, and one event this build
     * cannot read (a newer build's) would fail the query for the whole batch.
     */
    @Query(nativeQuery = true, value = """
            SELECT e.order_id AS "orderId", e.version AS "version", e.schema_version AS "schemaVersion",
                   cast(e.order_snapshot AS text) AS "orderSnapshot"
            FROM order_events e
            JOIN unnest(cast(:orderIds AS text[]), cast(:versions AS bigint[])) AS k(order_id, version)
              ON e.order_id = k.order_id AND e.version = k.version""")
    List<StoredSnapshot> findSnapshots(@Param("orderIds") String[] orderIds, @Param("versions") Long[] versions);

    /** The entries about one execution of the order, in version order (SPEC-0044). */
    List<OrderEvent> findByOrderIdAndExecIdOrderByVersionAsc(String orderId, String execId);

    /**
     * The command with this commandId that the order has already applied, as its stored JSON: empty when
     * there is none, an empty string when its event stores no command.
     *
     * <p>Not the entity: a command this build cannot map would fail the lookup (SPEC-0205).
     */
    @Query(nativeQuery = true, value = """
            SELECT coalesce(cast(e.command AS text), '')
            FROM order_events e
            WHERE e.order_id = :orderId AND e.command_id = :commandId""")
    Optional<String> findCommandJson(@Param("orderId") String orderId, @Param("commandId") String commandId);

    /** The latest event at or below a target version — the basis for replay. */
    Optional<OrderEvent> findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc(
            String orderId, long version);
}
