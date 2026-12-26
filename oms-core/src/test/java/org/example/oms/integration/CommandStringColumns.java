package org.example.oms.integration;

import static java.util.Map.entry;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.example.common.model.cmd.Command;

import com.fasterxml.jackson.annotation.JsonSubTypes;

import jakarta.validation.constraints.Size;

/**
 * Where each string of the command API is stored, and the comparison of its limit with those columns
 * (SPEC-0150). A property is named by the model that declares it: {@code Order.clOrdId}.
 */
final class CommandStringColumns {

    /** The property is in no column of its own (every applied command is also in the event's JSON). */
    static final List<String> NOT_STORED = List.of();

    /** The commands that name an order. */
    private static final List<String> OF_AN_ORDER = List.of(
            "OrderAcceptCmd", "OrderRejectCmd", "OrderCancelCmd", "OrderCancelRequestCmd", "OrderCancelRejectCmd",
            "OrderExpireCmd", "OrderCloseCmd", "OrderPlaceCmd", "OrderReplaceRequestCmd", "OrderReplaceCmd",
            "ExecutionBustCmd", "ExecutionWhackCmd", "ExecutionCorrectCmd");

    private static final List<String> ORDER_ID = List.of(
            "orders.order_id", "executions.order_id", "order_events.order_id", "order_event_keys.order_id",
            "outbox.order_id", "order_execution_projection.order_id", "command_log.order_id",
            // As the parent of an order placed from it, and as the cause of another order's event.
            "orders.parent_order_id", "order_execution_projection.parent_order_id", "order_events.caused_by_order_id",
            // As the root of its tree, the Kafka key, and the correlation id of a command sent without one.
            "orders.root_order_id", "executions.root_order_id", "order_events.root_order_id",
            "order_execution_projection.root_order_id", "outbox.aggregate_id",
            "order_events.correlation_id", "outbox.correlation_id");

    private static final List<String> EXEC_ID = List.of(
            "executions.execid", "order_events.exec_id", "outbox.exec_id", "order_execution_projection.execid");

    /** Every string property of every command, with the columns it is written to. */
    static final Map<String, List<String>> COLUMNS = columns();

    /** The tables a command is stored in. */
    static final Set<String> TABLES = Set.of("orders", "executions", "order_events", "order_event_keys", "outbox",
            "order_execution_projection", "command_log");

    /** Their text columns that hold no string of the command API. */
    static final Set<String> OTHER_COLUMNS = Set.of(
            // Who sent it: cut to this width by CommandOrigin.
            "order_events.principal", "command_log.principal",
            // Enum names.
            "orders.state", "orders.cancel_state", "orders.exec_inst", "orders.handl_inst", "orders.security_id_source",
            "orders.leg", "orders.position_effect", "orders.price_type", "orders.ord_type", "orders.side", "orders.time_in_force",
            "executions.status", "executions.security_id_source",
            "order_events.event", "order_events.resulting_state", "order_events.source",
            "order_execution_projection.leg", "order_execution_projection.side", "order_execution_projection.ord_type",
            "order_execution_projection.state", "command_log.source", "command_log.outcome", "outbox.aggregate_type",
            // Written by the OMS from its own values, or by nothing.
            "command_log.reason", "outbox.topic", "outbox.dead_letter_topic", "outbox.payload_type", "outbox.last_error",
            "outbox.trace_parent", "executions.execution_id", "executions.secondary_execid");

    private CommandStringColumns() {}

    private static Map<String, List<String>> columns() {
        Map<String, List<String>> columns = new HashMap<>(Map.ofEntries(
                entry("Command.type", List.of("command_log.type")),
                entry("Command.version", NOT_STORED),
                entry("Command.commandId",
                        List.of("order_events.command_id", "order_event_keys.command_id", "command_log.command_id")),
                entry("Command.correlationId", List.of("order_events.correlation_id", "outbox.correlation_id")),
                entry("Command.causationId", List.of("order_events.causation_id")),

                entry("Order.orderId", ORDER_ID),
                entry("Order.parentOrderId", List.of("orders.parent_order_id", "order_execution_projection.parent_order_id")),
                entry("Order.rootOrderId", List.of("orders.root_order_id", "executions.root_order_id",
                        "order_events.root_order_id", "order_execution_projection.root_order_id", "outbox.aggregate_id",
                        "order_events.correlation_id", "outbox.correlation_id")),
                entry("Order.sessionId", List.of("orders.session_id", "order_execution_projection.session_id")),
                entry("Order.clOrdId", List.of("orders.cl_ord_id", "order_execution_projection.cl_ord_id")),
                entry("Order.account", List.of("orders.account", "order_execution_projection.account")),
                entry("Order.origClOrdId", List.of("orders.orig_cl_ord_id")),
                entry("Order.securityDesc", List.of("orders.security_desc")),
                entry("Order.securityType", List.of("orders.security_type")),
                entry("Order.maturityMonthYear", List.of("orders.maturity_month_year")),
                entry("Order.underlyingSecurityType", List.of("orders.underlying_security_type")),
                entry("Order.securityId", List.of("orders.security_id", "order_execution_projection.security_id")),
                entry("Order.symbol", List.of("orders.symbol", "order_execution_projection.symbol")),
                entry("Order.exDestination", List.of("orders.ex_destination", "order_execution_projection.ex_destination")),
                entry("Order.settlCurrency", List.of("orders.settl_currency", "order_execution_projection.settl_currency")),
                entry("Order.securityExchange", List.of("orders.security_exchange")),
                entry("Order.text", List.of("orders.text")),

                entry("Execution.execId", EXEC_ID),
                entry("Execution.orderId", ORDER_ID),
                entry("Execution.execType", List.of("executions.exec_type", "order_execution_projection.exec_type")),
                entry("Execution.execRefId", List.of("executions.exec_ref_id")),
                entry("Execution.lastMkt", List.of("executions.last_mkt", "order_execution_projection.last_mkt")),
                entry("Execution.lastCapacity", List.of("executions.last_capacity", "order_execution_projection.last_capacity")),
                entry("Execution.symbol", List.of("executions.symbol")),
                entry("Execution.securityId", List.of("executions.security_id")),

                // The refusal's reason. The others' text is kept in the order's notices (JSON) or the event only.
                entry("OrderRejectCmd.text", List.of("orders.reject_reason")),
                entry("OrderCancelRejectCmd.text", List.of("orders.reject_reason")),
                entry("OrderCancelCmd.text", NOT_STORED),
                entry("OrderExpireCmd.text", NOT_STORED),
                entry("OrderCloseCmd.text", NOT_STORED),
                entry("OrderReplaceCmd.text", NOT_STORED),

                entry("OrderPlaceCmd.exDestination", List.of("orders.ex_destination", "order_execution_projection.ex_destination")),
                entry("ExecutionBustCmd.executionId", EXEC_ID),
                entry("ExecutionWhackCmd.executionId", EXEC_ID),
                entry("ExecutionCorrectCmd.execId", EXEC_ID),
                // The execution corrected is the one its event names.
                entry("ExecutionCorrectCmd.execRefId", List.of("executions.exec_ref_id", "order_events.exec_id"))));
        OF_AN_ORDER.forEach(command -> columns.put(command + ".orderId", ORDER_ID));
        return Map.copyOf(columns);
    }

    /** The limit of every string property of every command and its nested models; {@link Integer#MAX_VALUE} without one. */
    static Map<String, Integer> limits() {
        Map<String, Integer> limits = new TreeMap<>();
        Set<Class<?>> seen = new HashSet<>();
        for (JsonSubTypes.Type command : Command.class.getAnnotation(JsonSubTypes.class).value()) {
            collect(command.value(), limits, seen);
        }
        return limits;
    }

    private static void collect(Class<?> model, Map<String, Integer> limits, Set<Class<?>> seen) {
        if (!seen.add(model)) {
            return;
        }
        for (Method getter : model.getMethods()) {
            if (!getter.getName().startsWith("get") || getter.getParameterCount() > 0 || Modifier.isStatic(getter.getModifiers())) {
                continue;
            }
            Class<?> type = getter.getReturnType();
            if (type == String.class) {
                String name = getter.getName().substring(3);
                Size size = getter.getAnnotation(Size.class);
                limits.put(getter.getDeclaringClass().getSimpleName() + "." + Character.toLowerCase(name.charAt(0)) + name.substring(1),
                        size != null ? size.max() : Integer.MAX_VALUE);
            } else if (!type.isEnum() && type.getPackage() == Command.class.getPackage()) {
                collect(type, limits, seen);
            }
        }
    }

    /**
     * What is wrong between the limits and the database: a property whose columns nobody named, a column
     * that does not exist, and a limit above its column's length.
     *
     * @param limits the limit of each property
     * @param columnLengths the length of each {@code table.column}
     */
    static List<String> drift(Map<String, Integer> limits, Map<String, Integer> columnLengths) {
        List<String> drift = new ArrayList<>();
        limits.forEach((property, limit) -> {
            List<String> columns = COLUMNS.get(property);
            if (columns == null) {
                drift.add(property + " is not in COLUMNS: say where it is stored");
                return;
            }
            for (String column : columns) {
                Integer length = columnLengths.get(column);
                if (length == null) {
                    drift.add(property + ": no column " + column);
                } else if (limit > length) {
                    drift.add(property + " allows " + limit + " characters, " + column + " holds " + length);
                }
            }
        });
        return drift;
    }
}
