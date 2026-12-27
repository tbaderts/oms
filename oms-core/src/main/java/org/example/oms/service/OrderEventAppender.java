package org.example.oms.service;

import java.time.Instant;

import org.example.common.model.Execution;
import org.example.common.model.ExecutionStatus;
import org.example.common.model.Order;
import org.example.common.model.cmd.Command;
import org.example.common.state.ExecutionStatusMachineConfig;
import org.example.common.state.StateMachine;
import org.example.common.state.StateTransitionException;
import org.example.oms.mapper.AvroPayloadCodec;
import org.example.oms.mapper.ExecutionMessageMapper;
import org.example.oms.mapper.OrderMessageMapper;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.model.OrderEventSchemaVersion;
import org.example.oms.model.OutboxMessage;
import org.example.oms.projection.StagedMessage;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.repository.OutboxRepository;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
import org.example.oms.service.metrics.OrderFlowMetrics;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import org.example.oms.service.command.LoadedOrders;
import org.example.oms.service.command.CommandContext;
import org.example.oms.service.command.CommandOrigin;

/**
 * The single place a state change is recorded and staged for publication.
 *
 * <p>Every path that changes an order — create, accept, execute — calls this, so the event log and
 * the outbox cannot drift apart from the order table. Both writes happen inside the caller's
 * transaction, which is what makes the outbox atomic with the state change; the actual Kafka send
 * is left to {@link OutboxRelay}.
 *
 * <p>Before this existed, only the create path wrote an event row and only the create path wrote an
 * outbox row, so an order's log recorded its birth and nothing afterwards.
 */
@Component
@Slf4j
public class OrderEventAppender {

    private final OrderEventRepository orderEventRepository;
    private final OutboxRepository outboxRepository;
    private final String orderTopic;
    private final String executionTopic;
    private final AvroPayloadCodec payloadCodec;
    private final OrderFlowMetrics orderFlowMetrics;
    private final ExecutionRepository executionRepository;
    private final ExecutionMessageMapper executionMessageMapper;
    private final StateMachine<ExecutionStatus> executionStatuses = ExecutionStatusMachineConfig.create();
    private final OutboxNudge outboxNudge;
    private final WriterSchemaIds writerSchemaIds;
    private final OrderSnapshotCodec snapshotCodec;
    private final OutboxTraceContext traces;

    public OrderEventAppender(
            OrderEventRepository orderEventRepository,
            OutboxRepository outboxRepository,
            @Value("${kafka.order-topic:oms_orders}") String orderTopic,
            @Value("${kafka.execution-topic:oms_executions}") String executionTopic,
            AvroPayloadCodec payloadCodec,
            OrderFlowMetrics orderFlowMetrics,
            ExecutionRepository executionRepository,
            ExecutionMessageMapper executionMessageMapper,
            OutboxNudge outboxNudge,
            WriterSchemaIds writerSchemaIds,
            OrderSnapshotCodec snapshotCodec,
            OutboxTraceContext traces) {
        this.traces = traces;
        this.snapshotCodec = snapshotCodec;
        this.orderEventRepository = orderEventRepository;
        this.outboxRepository = outboxRepository;
        this.orderTopic = orderTopic;
        this.executionTopic = executionTopic;
        this.payloadCodec = payloadCodec;
        this.orderFlowMetrics = orderFlowMetrics;
        this.executionRepository = executionRepository;
        this.executionMessageMapper = executionMessageMapper;
        this.outboxNudge = outboxNudge;
        this.writerSchemaIds = writerSchemaIds;
    }

    /**
     * Stages a projection's message for publication, in the caller's transaction (SPEC-0020). The
     * outbox stays written in this one place; the payload is the record's Avro encoding and its type
     * the record's schema name, so the publisher needs no column or case per message type.
     */
    public void stageMessage(StagedMessage message) {
        stage(
                OutboxMessage.builder()
                        .aggregateType(OutboxMessage.AggregateType.PROJECTION)
                        .aggregateId(message.key())
                        .orderId(message.orderId())
                        .traceParent(traces.current())
                        .topic(message.topic())
                        .aggregateVersion(message.version())
                        .payloadType(message.payload().getSchema().getFullName())
                        // The schema the payload is encoded with, so the relay can resolve it against
                        // a later version of the record (SPEC-0049); null until its id is known.
                        .payloadSchemaId(writerSchemaIds != null
                                ? writerSchemaIds.idFor(message.topic(), message.payload().getSchema())
                                : null)
                        .payload(payloadCodec.encode(message.payload()))
                        .createdAt(Instant.now())
                        .attempts(0)
                        .build());
    }

    /**
     * Records an order state change and stages the resulting order for publication.
     *
     * @return the version assigned to the appended event
     */
    public long appendOrderEvent(Order order, Event event, Command command) {
        return appendOrderEvent(order, event, command, null, null, true);
    }

    /**
     * Records a change of a client order that one of its market orders' events caused (SPEC-0022), and
     * stages the resulting order for publication. The event names the causing event.
     *
     * @return the version assigned to the appended event
     */
    public long appendOrderEvent(Order order, Event event, Command command, Cause cause) {
        return appendOrderEvent(order, event, command, null, cause, true);
    }

    /**
     * As {@link #appendOrderEvent(Order, Event, Command, Cause)}, for a second event of the same order
     * caused by the same command: the resolution of a client order's pending cancel or replace
     * (SPEC-0023). It stores the command but not its id, which the first event holds under the order's
     * (order_id, command_id) key.
     */
    public long appendFollowUpEvent(Order order, Event event, Command command, Cause cause) {
        return appendOrderEvent(order, event, command, null, cause, false);
    }

    /**
     * Records an order state change about one execution, or about none when {@code execId} is null,
     * and stages the resulting order for publication (SPEC-0044).
     */
    private long appendOrderEvent(Order order, Event event, Command command, String execId, Cause cause, boolean recordCommandId) {
        // The order's version is the version of its latest event (SPEC-0027): the next one is taken
        // from the order and set on it, so the row, the snapshot and the message all carry it.
        long version = order.getTxNr() + 1;
        order.setTxNr(version);

        // Who caused the change and what it changed (SPEC-0049): the command's ids, where it entered
        // the OMS, and the diff from the order as this transaction loaded it.
        JsonNode saved = LoadedOrders.toJson(order);
        String changes = OrderChanges
                .diff(LoadedOrders.before(order.getOrderId()), saved)
                .toString();
        CommandOrigin origin = CommandContext.current();

        OrderEvent appended =
                OrderEvent.builder()
                        .orderId(order.getOrderId())
                        .version(version)
                        .event(event)
                        .transaction(command)
                        .commandId(recordCommandId ? commandIdOf(command) : null)
                        .execId(execId)
                        .resultingState(order.getState())
                        .orderSnapshot(snapshotCodec.encode(order))
                        .schemaVersion(OrderEventSchemaVersion.CURRENT)
                        .correlationId(correlationIdOf(command, order))
                        .causationId(command != null ? command.getCausationId() : null)
                        .principal(origin != null ? origin.principal() : null)
                        .source(origin != null ? origin.source() : null)
                        .changes(changes)
                        // The tree it belongs to, and the child event that caused it (SPEC-0022).
                        .rootOrderId(partitionKey(order))
                        .causedByOrderId(cause != null ? cause.orderId() : null)
                        .causedByVersion(cause != null ? cause.version() : null)
                        .timeStamp(Instant.now())
                        .build();
        try {
            // Flushed here so a concurrent writer surfaces now, as the conflict it is.
            orderEventRepository.saveAndFlush(appended);
        } catch (DataIntegrityViolationException e) {
            if (violates(e, VERSION_CONSTRAINT)) {
                throw new OptimisticLockingFailureException(
                        "Order " + order.getOrderId() + " was modified concurrently (event version "
                                + version + " already exists)",
                        e);
            }
            if (violates(e, COMMAND_ID_CONSTRAINT)) {
                throw new DuplicateCommandException(order.getOrderId(), commandIdOf(command), e);
            }
            throw e;
        }

        // A second event in this transaction diffs from this one's result.
        LoadedOrders.remember(order.getOrderId(), saved);

        // A pointer (SPEC-0047): the relay reads the order back from this event's snapshot, so the
        // order is serialized once per change, here in order_events, not again in the outbox.
        stage(
                OutboxMessage.builder()
                        .aggregateType(OutboxMessage.AggregateType.ORDER)
                        .aggregateId(partitionKey(order))
                        .orderId(order.getOrderId())
                        // For the relay's publish span (SPEC-0082).
                        .correlationId(correlationIdOf(command, order))
                        .traceParent(traces.current())
                        .topic(orderTopic)
                        .aggregateVersion(version)
                        .createdAt(Instant.now())
                        .attempts(0)
                        .build());

        // Counted once the transaction commits (SPEC-0038).
        orderFlowMetrics.recordEvent(event);

        log.debug(
                "Appended {} v{} for order {} and staged it for {}",
                event,
                version,
                order.getOrderId(),
                orderTopic);

        return version;
    }

    /**
     * Records a fill and stages both the execution and the order it changed.
     *
     * <p>Both are published: consumers tracking fills read the executions topic, consumers tracking
     * order state read the orders topic. The fill with its order (the order-executions topic) is
     * staged afterwards by the order-execution projection, through {@link #stageMessage}.
     *
     * <p>The execution is staged under the order's partition key, not its execId, because the
     * aggregate id is the Kafka key: all fills of one order tree then land on one partition and are
     * consumed in order.
     */
    public long appendExecutionEvent(Order order, Execution execution, Event event, Command command) {
        long version = appendOrderEvent(order, event, command, execution.getExecId(), null, true);
        // The execution row points at the event that applied it, and carries the Kafka key (SPEC-0044).
        execution.recordApplied(version, partitionKey(order));
        orderFlowMetrics.recordFill(order.getSide(), execution.getLastQty());
        stageExecutionPointer(order, execution.getExecId(), version, command);
        return version;
    }

    /**
     * A pointer (SPEC-0047): the relay reads the execution back by (order_id, execid); the root order id
     * it needs is this row's key, so no copy of the order is staged.
     */
    private void stageExecutionPointer(Order order, String execId, long version, Command command) {
        stage(
                OutboxMessage.builder()
                        .aggregateType(OutboxMessage.AggregateType.EXECUTION)
                        .aggregateId(partitionKey(order))
                        .orderId(order.getOrderId())
                        .execId(execId)
                        .correlationId(correlationIdOf(command, order))
                        .traceParent(traces.current())
                        .topic(executionTopic)
                        .aggregateVersion(version)
                        .createdAt(Instant.now())
                        .attempts(0)
                        .build());
        log.debug("Staged execution {} for order {} to {}", execId, order.getOrderId(), executionTopic);
    }

    /**
     * Records a bust, correction or whack of one of the order's executions (SPEC-0044, SPEC-0030): one
     * order event naming the execution taken off, its new status, and what consumers of
     * {@code oms_executions} see, staged under the order's key after the fill it reverses:
     *
     * <ul>
     *   <li>a bust or whack: the execution with ExecType H and {@code execRefId} = itself, and the
     *       order's quantities after the change, as a full payload (its stored row keeps the venue's
     *       ExecType, so a pointer to it would publish that);
     *   <li>a correction: the same for the execution corrected (ExecType G), and the correcting execution,
     *       saved APPLIED with ExecType G and {@code execRefId} = the corrected one, published through a
     *       pointer like a fill (SPEC-0030 D10).
     * </ul>
     *
     * The {@code OrderExecution} record on {@code oms_order_executions} is the projection's to stage
     * ({@code ProjectTask}), from {@link LifecycleRecord#record()}, as for fills (SPEC-0030 D2).
     *
     * <p>The caller has already applied the quantity and state change to the order and saved it. The
     * execution is looked up and its status transition checked before anything is written, so a
     * refusal writes nothing.
     *
     * @param correcting the correcting execution for {@code EXEC_CORRECT}, as built from the command;
     *     null for a bust or whack
     * @throws IllegalArgumentException if the event is not an execution lifecycle event, the order has
     *     no execution with this execId, or a correction comes without its correcting execution
     * @throws StateTransitionException if the execution's status does not allow the event, such as a
     *     second bust of the same execution
     */
    public LifecycleRecord recordExecutionLifecycle(
            Order order, String execId, Event event, Command command, Execution correcting) {
        ExecutionLifecycleEffect effect = ExecutionLifecycleEffect.of(event);
        if ((effect == ExecutionLifecycleEffect.CORRECT) != (correcting != null)) {
            throw new IllegalArgumentException(event + (correcting == null
                    ? " needs the correcting execution" : " takes no correcting execution"));
        }
        Execution execution = executionRepository
                .findByOrderIdAndExecId(order.getOrderId(), execId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "No execution " + execId + " on order " + order.getOrderId()));
        ExecutionStatus from = execution.getStatus();
        if (!executionStatuses.isValidTransition(from, effect.getResultingStatus())) {
            throw new StateTransitionException(
                    from,
                    effect.getResultingStatus(),
                    String.format(
                            "%s not allowed for execution %s of order %s in status %s",
                            event, execId, order.getOrderId(), from));
        }

        long version = appendOrderEvent(order, event, command, execId, null, true);
        execution.recordReversal(effect.getResultingStatus(), version);

        // The execution taken off, as consumers of oms_executions see it: ExecType H (busted) or G
        // (corrected), naming itself in execRefId, with the order's quantities after the change. A copy:
        // the stored execution keeps what the venue reported, so a pointer to it would publish that. The
        // message names the stored values next to them, for filters on the stream (SPEC-0170).
        Execution takenOff = execution.toBuilder()
                .execType(effect.getExecType())
                .execRefId(execId)
                .cumQty(order.getCumQty())
                .leavesQty(order.getLeavesQty())
                .avgPx(order.getAvgPx())
                .build();
        stageMessage(new StagedMessage(executionTopic, partitionKey(order), order.getOrderId(), version,
                executionMessageMapper.toTakenOffMessage(takenOff, execution, order, version)));

        Execution record = takenOff;
        if (correcting != null) {
            // The correcting execution counts like a fill: saved APPLIED and published through a pointer.
            record = correcting.toBuilder()
                    .execType(effect.getExecType())
                    .execRefId(execId)
                    .cumQty(order.getCumQty())
                    .leavesQty(order.getLeavesQty())
                    .avgPx(order.getAvgPx())
                    .build();
            record.recordApplied(version, partitionKey(order));
            record = executionRepository.save(record);
            stageExecutionPointer(order, record.getExecId(), version, command);
        }

        log.debug(
                "Recorded {} v{} - orderId={}, execId={}, status {} -> {}{}",
                event,
                version,
                order.getOrderId(),
                execId,
                from,
                effect.getResultingStatus(),
                correcting != null ? ", corrected by " + record.getExecId() : "");

        return new LifecycleRecord(version, record);
    }

    /** As {@link #recordExecutionLifecycle} for a bust or whack, returning the event's version. */
    public long appendExecutionLifecycleEvent(Order order, String execId, Event event, Command command) {
        return recordExecutionLifecycle(order, execId, event, command, null).version();
    }

    /**
     * What a bust, whack or correction recorded: the event's version, and the execution consumers are
     * told about (the H copy, or the correcting execution) for the projection.
     */
    public record LifecycleRecord(long version, Execution record) {}

    /**
     * Stages a row in the caller's transaction, and asks the relay to drain once it commits
     * (SPEC-0048), so publication does not wait for the relay's poll.
     */
    private void stage(OutboxMessage message) {
        outboxRepository.save(message);
        outboxNudge.afterCommit();
    }

    /**
     * The Kafka key of every message staged for the order: its root order id, or its own id when it
     * has none. Every record of one order tree then lands on one partition of each topic and is
     * consumed in commit order. Today every order is its own root, so the key is the order id.
     */
    public static String partitionKey(Order order) {
        return OrderMessageMapper.rootOrderIdOf(order);
    }

    /**
     * The correlation id the caller sent, or the order's root order id when it sent none (SPEC-0145),
     * so the events of one order tree can always be found together.
     */
    private static String correlationIdOf(Command command, Order order) {
        String sent = command != null ? command.getCorrelationId() : null;
        return sent != null && !sent.isBlank() ? sent : partitionKey(order);
    }

    /**
     * The command's commandId, or null when it has none. Every command may carry one (SPEC-0025: the
     * Kafka header always does), and it is stored for each; only the lifecycle pipeline refuses a
     * repeated one, through {@code DeduplicateCommandTask}.
     */
    public static String commandIdOf(Command command) {
        return command == null ? null : command.getCommandId();
    }

    /**
     * Whether the insert violated the given unique constraint of {@code order_events}.
     *
     * <ul>
     *   <li>{@code (order_id, version)}: the insert lost a race for the next version. The loser's
     *       whole command is rolled back and reported as a concurrent modification (409, or a Kafka
     *       retry), as Hibernate's {@code @Version} check did before.
     *   <li>{@code (order_id, command_id)}: the command was already applied to the order, and two
     *       deliveries raced past the dedup lookup. Reported as the same duplicate-command refusal the
     *       lookup gives (SPEC-0046).
     * </ul>
     */
    private static boolean violates(DataIntegrityViolationException e, String constraint) {
        return ConstraintViolations.names(e, constraint);
    }

    private static final String VERSION_CONSTRAINT = "uq_order_events_order_id_version";
    private static final String COMMAND_ID_CONSTRAINT = "uq_order_events_order_id_command_id";
}
