package org.example.oms.service.command;

import java.math.BigDecimal;

import org.example.common.model.Execution;
import org.example.common.model.Order;
import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.ExecutionBustCmd;
import org.example.common.model.cmd.ExecutionCorrectCmd;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.ExecutionWhackCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.model.cmd.OrderReplaceCmd;
import org.example.common.model.cmd.OrderReplaceRequestCmd;
import org.example.oms.service.ProcessorResult;

/**
 * What an applied command did, as the {@code key=value} pairs of its log line (SPEC-0141): read from
 * the order and execution its processor saved. A value that is null prints as {@code -}.
 */
final class CommandFacts {

    private CommandFacts() {}

    static String of(Command command, ProcessorResult result) {
        Order order = result.getOrder() != null ? result.getOrder() : new Order();
        Facts facts = new Facts();
        switch (command) {
            case OrderCreateCmd create -> facts
                    .add("account", order.getAccount())
                    .add("symbol", order.getSymbol())
                    .add("side", order.getSide())
                    .add("orderQty", order.getOrderQty())
                    .add("ordType", order.getOrdType())
                    .add("price", order.getPrice())
                    .add("state", order.getState());
            case ExecutionCreateCmd fill -> {
                Execution execution = result.getExecution() != null ? result.getExecution() : new Execution();
                facts.add("execId", execution.getExecId())
                        .add("lastQty", execution.getLastQty())
                        .add("lastPx", execution.getLastPx());
                quantities(facts, order);
            }
            case OrderReplaceRequestCmd replace -> replaced(facts, order);
            case OrderReplaceCmd replace -> replaced(facts, order);
            case OrderPlaceCmd place -> facts
                    .add("state", order.getState())
                    .add("placeQty", order.getPlaceQty())
                    .add("marketOrderId", result.getResultId());
            case ExecutionBustCmd bust -> executionChanged(facts, order, result);
            case ExecutionWhackCmd whack -> executionChanged(facts, order, result);
            case ExecutionCorrectCmd correction -> executionChanged(facts, order, result);
            default -> facts.add("state", order.getState());
        }
        return facts.toString();
    }

    private static void executionChanged(Facts facts, Order order, ProcessorResult result) {
        facts.add("execId", result.getResultId()).add("action", result.getAction());
        quantities(facts, order);
    }

    private static void quantities(Facts facts, Order order) {
        facts.add("cumQty", order.getCumQty())
                .add("leavesQty", order.getLeavesQty())
                .add("state", order.getState());
    }

    private static void replaced(Facts facts, Order order) {
        facts.add("state", order.getState())
                .add("orderQty", order.getOrderQty())
                .add("price", order.getPrice());
        if (order.getPendingOrderQty() != null) {
            facts.add("pendingOrderQty", order.getPendingOrderQty());
        }
        if (order.getPendingPrice() != null) {
            facts.add("pendingPrice", order.getPendingPrice());
        }
    }

    /** The pairs, in the order they were added. */
    private static final class Facts {
        private final StringBuilder text = new StringBuilder();

        Facts add(String key, Object value) {
            if (!text.isEmpty()) {
                text.append(' ');
            }
            text.append(key).append('=').append(switch (value) {
                case null -> "-";
                case BigDecimal decimal -> decimal.toPlainString();
                default -> value.toString();
            });
            return this;
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }

    /** The id a create brings for its new order; null when it brings none, and for every other command. */
    static String chosenOrderId(Command command) {
        String orderId = command instanceof OrderCreateCmd create && create.getOrder() != null ? create.getOrder().getOrderId() : null;
        return orderId != null && !orderId.isBlank() ? orderId : null;
    }

    /** A create's clOrdId, the client's own name of the order; null for every other command. */
    static String clOrdId(Command command) {
        return command instanceof OrderCreateCmd create && create.getOrder() != null ? create.getOrder().getClOrdId() : null;
    }
}
