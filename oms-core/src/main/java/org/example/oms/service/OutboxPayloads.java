package org.example.oms.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.example.common.model.Execution;
import org.example.oms.mapper.ExecutionMessageMapper;
import org.example.oms.mapper.OrderMessageMapper;
import org.example.oms.mapper.OutboxRecordMapper;
import org.example.oms.model.OutboxMessage;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.repository.OrderEventRepository.StoredSnapshot;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * Turns claimed outbox rows into the records to publish (SPEC-0047).
 *
 * <p>ORDER and EXECUTION rows staged since SPEC-0047 are pointers: they name the order, the version
 * and, for EXECUTION, the execution, and carry no payload. Their record is built here from what the
 * state change stored: the order's snapshot in {@code order_events}, read by {@code (order_id, version)},
 * and the execution in {@code executions}, read by {@code (order_id, execid)}. The snapshot is so
 * written once per change instead of three times.
 *
 * <p>Rows that carry payloads (PROJECTION rows, and ORDER and EXECUTION rows staged before
 * SPEC-0047) are mapped from their payloads by {@link OutboxRecordMapper}, as before.
 *
 * <p>The relay calls this on its drain thread, in the claiming transaction, before any send. A
 * pointer whose target is missing is a definitive failure: the target was committed in the same
 * transaction as the row, so it cannot be a race.
 */
@Slf4j
@Component
public class OutboxPayloads {

    /** A row's record, or why it has none. */
    public record Resolution(Object record, RuntimeException failure) {

        static Resolution of(Object record) {
            return new Resolution(record, null);
        }

        static Resolution failed(RuntimeException failure) {
            return new Resolution(null, failure);
        }
    }

    private final OrderEventRepository orderEventRepository;
    private final ExecutionRepository executionRepository;
    private final OrderMessageMapper orderMessageMapper;
    private final ExecutionMessageMapper executionMessageMapper;
    private final OutboxRecordMapper outboxRecordMapper;
    private final OrderSnapshotCodec snapshotCodec;

    public OutboxPayloads(
            OrderEventRepository orderEventRepository,
            ExecutionRepository executionRepository,
            OrderMessageMapper orderMessageMapper,
            ExecutionMessageMapper executionMessageMapper,
            OutboxRecordMapper outboxRecordMapper,
            OrderSnapshotCodec snapshotCodec) {
        this.snapshotCodec = snapshotCodec;
        this.orderEventRepository = orderEventRepository;
        this.executionRepository = executionRepository;
        this.orderMessageMapper = orderMessageMapper;
        this.executionMessageMapper = executionMessageMapper;
        this.outboxRecordMapper = outboxRecordMapper;
    }

    /** Names one event: an order and its version. */
    private record EventKey(String orderId, long version) {

        static EventKey of(OutboxMessage row) {
            return new EventKey(row.getOrderId(), row.getAggregateVersion());
        }
    }

    /** Names one execution: an order and the venue's id for the fill. */
    private record ExecutionKey(String orderId, String execId) {

        static ExecutionKey of(OutboxMessage row) {
            return new ExecutionKey(row.getOrderId(), row.getExecId());
        }
    }

    /**
     * Resolves each row; a row whose record cannot be built gets the failure instead.
     *
     * <p>The targets of all pointer rows are read first, in at most one query for the events and one
     * for the executions, whatever the number of rows (SPEC-0142). A database error in
     * such a query is no row's failure: it is thrown, so that the drain rolls back and costs no row an
     * attempt. A target that is missing or cannot be read fails its own rows only.
     */
    public Map<OutboxMessage, Resolution> resolve(List<OutboxMessage> rows) {
        List<OutboxMessage> pointers = rows.stream().filter(OutboxPayloads::isPointer).toList();
        Map<EventKey, StoredSnapshot> events = eventsOf(pointers);
        Function<ExecutionKey, Execution> executions = executionsOf(pointers);

        Map<OutboxMessage, Resolution> resolved = new HashMap<>();
        // A fill stages an ORDER and an EXECUTION pointer of the same (order, version): one decoded
        // snapshot serves both (SPEC-0105).
        Map<EventKey, org.example.common.model.Order> snapshots = new HashMap<>();
        for (OutboxMessage row : rows) {
            try {
                resolved.put(row, Resolution.of(recordOf(row, events, executions, snapshots)));
            } catch (RuntimeException e) {
                resolved.put(row, Resolution.failed(e));
            }
        }
        return resolved;
    }

    private Map<EventKey, StoredSnapshot> eventsOf(List<OutboxMessage> pointers) {
        List<EventKey> keys = pointers.stream().map(EventKey::of).distinct().toList();
        if (keys.isEmpty()) {
            return Map.of();
        }
        return orderEventRepository
                .findSnapshots(
                        keys.stream().map(EventKey::orderId).toArray(String[]::new),
                        keys.stream().map(EventKey::version).toArray(Long[]::new))
                .stream()
                .collect(Collectors.toMap(event -> new EventKey(event.getOrderId(), event.getVersion()), event -> event));
    }

    /** Finds the executions of these pointers; null for one that does not exist. */
    private Function<ExecutionKey, Execution> executionsOf(List<OutboxMessage> pointers) {
        List<ExecutionKey> keys = pointers.stream()
                .filter(row -> row.getAggregateType() == OutboxMessage.AggregateType.EXECUTION)
                .map(ExecutionKey::of).distinct().toList();
        if (keys.isEmpty()) {
            return key -> null;
        }
        try {
            return executionRepository
                    .findByOrderIdsAndExecIds(
                            keys.stream().map(ExecutionKey::orderId).toArray(String[]::new),
                            keys.stream().map(ExecutionKey::execId).toArray(String[]::new))
                    .stream()
                    .collect(Collectors.toMap(
                            execution -> new ExecutionKey(execution.getOrderId(), execution.getExecId()), execution -> execution))
                    ::get;
        } catch (InvalidDataAccessApiUsageException e) {
            // Not the database: a stored execution cannot be mapped, for instance a newer build's status.
            // Reading them one by one fails only its row, and so does not stop the others for good.
            log.warn("Could not read the executions of an outbox batch together, reading each: {}", e.getMessage());
            return key -> executionRepository.findByOrderIdAndExecId(key.orderId(), key.execId()).orElse(null);
        }
    }

    private Object recordOf(
            OutboxMessage row,
            Map<EventKey, StoredSnapshot> events,
            Function<ExecutionKey, Execution> executions,
            Map<EventKey, org.example.common.model.Order> snapshots) {
        if (isPointer(row)) {
            return switch (row.getAggregateType()) {
                case ORDER -> orderMessageMapper.toOrderMessage(snapshotOf(row, events, snapshots), row.getAggregateVersion());
                // The account is the order's as of the fill, from the snapshot of the event the fill
                // appended (an order's account never changes) (SPEC-0105).
                case EXECUTION -> executionMessageMapper.toExecutionMessageUnderRoot(
                        executionOf(row, executions), row.getAggregateId(), snapshotOf(row, events, snapshots).getAccount(),
                        row.getAggregateVersion());
                default -> throw new IllegalStateException("Outbox row " + row.getId() + " of type "
                        + row.getAggregateType() + " cannot be a pointer");
            };
        }
        return outboxRecordMapper.toRecord(row);
    }

    /** A pointer names its order and carries no payload; every other row carries its payload. */
    static boolean isPointer(OutboxMessage row) {
        if (row.getOrderId() == null) {
            return false;
        }
        return switch (row.getAggregateType()) {
            case ORDER -> row.getOrderPayload() == null;
            case EXECUTION -> row.getExecutionPayload() == null;
            default -> false;
        };
    }

    /** The snapshot of the row's event, decoded once; one that cannot be decoded fails each of its rows alike. */
    private org.example.common.model.Order snapshotOf(
            OutboxMessage row, Map<EventKey, StoredSnapshot> events, Map<EventKey, org.example.common.model.Order> snapshots) {
        EventKey key = EventKey.of(row);
        org.example.common.model.Order decoded = snapshots.get(key);
        if (decoded != null) {
            return decoded;
        }
        StoredSnapshot event = events.get(key);
        if (event == null) {
            throw new IllegalStateException(String.format(
                    "Outbox row %d: no order_events row for order %s version %d",
                    row.getId(), row.getOrderId(), row.getAggregateVersion()));
        }
        if (event.getOrderSnapshot() == null) {
            throw new IllegalStateException(String.format(
                    "Outbox row %d: order_events row for order %s version %d has no snapshot",
                    row.getId(), row.getOrderId(), row.getAggregateVersion()));
        }
        // Through the upcasting codec (SPEC-0111): a row of a newer schema version is refused here and
        // the row fails resolution, so nothing decoded from it is published.
        org.example.common.model.Order snapshot = snapshotCodec.decode(
                event.getOrderSnapshot(), event.getSchemaVersion(), event.getVersion(), event.getOrderId());
        snapshots.put(key, snapshot);
        return snapshot;
    }

    private static Execution executionOf(OutboxMessage row, Function<ExecutionKey, Execution> executions) {
        Execution execution = executions.apply(ExecutionKey.of(row));
        if (execution == null) {
            throw new IllegalStateException(String.format(
                    "Outbox row %d: no execution %s for order %s version %d",
                    row.getId(), row.getExecId(), row.getOrderId(), row.getAggregateVersion()));
        }
        return execution;
    }
}
