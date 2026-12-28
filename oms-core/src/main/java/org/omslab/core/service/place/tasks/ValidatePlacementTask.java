package org.omslab.core.service.place.tasks;

import java.math.BigDecimal;

import org.omslab.common.model.Leg;
import org.omslab.common.model.OrdType;
import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.OrderPlaceCmd;
import org.omslab.common.orchestration.Task;
import org.omslab.common.orchestration.TaskResult;
import org.omslab.core.model.OrderTaskContext;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.service.tree.ClientLimit;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Checks a placement against its client order (SPEC-0022): the client order must be a LIVE client
 * order (leg CLI), the quantity positive and at most the unplaced quantity (orderQty - placeQty), a
 * price the placement carries positive (SPEC-0102), and a limit market order must have a price. The type and the price
 * must keep to the client order's limit ({@link ClientLimit}, SPEC-0178). The checks run under the tree's root lock
 * ({@link PlaceOrderTask}), so they cannot race another placement or a replace of the client order. A market order's pending orderQty
 * increase is reserved against the unplaced quantity until the venue answers (SPEC-0023 D6).
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class ValidatePlacementTask implements Task<OrderTaskContext> {

    private final OrderRepository orderRepository;

    private BigDecimal pendingIncreases(Order client) {
        BigDecimal sum = orderRepository.sumPendingIncreases(client.getOrderId());
        return sum != null ? sum : BigDecimal.ZERO;
    }

    @Override
    public TaskResult execute(OrderTaskContext context) {
        OrderPlaceCmd command = (OrderPlaceCmd) context.getCommand();
        Order client = context.<Order>get(PlaceOrderTask.CLIENT).orElseThrow();

        if (client.getLeg() != Leg.CLI) {
            return refuse(context, client.getOrderId() + " is a market order; OrderPlaceCmd places from a client order");
        }
        if (client.getState() != State.LIVE) {
            return refuse(context, "client order " + client.getOrderId() + " is " + client.getState()
                    + "; only a LIVE client order can be placed from");
        }
        if (client.getCancelState() == org.omslab.common.model.CancelState.PCXL
                || client.getCancelState() == org.omslab.common.model.CancelState.PMOD) {
            // One request at a time on the tree (SPEC-0023 D8): a new market order would escape it.
            return refuse(context, "a cancel or replace is pending on client order " + client.getOrderId()
                    + "; place after it is answered");
        }
        BigDecimal qty = command.getOrderQty();
        if (qty == null || qty.signum() <= 0) {
            return refuse(context, "orderQty must be positive");
        }
        BigDecimal placed = client.getPlaceQty() != null ? client.getPlaceQty() : BigDecimal.ZERO;
        BigDecimal unplaced = client.getOrderQty().subtract(placed)
                .subtract(pendingIncreases(client));
        if (qty.compareTo(unplaced) > 0) {
            return refuse(context, "placement of " + qty.stripTrailingZeros().toPlainString()
                    + " exceeds the unplaced quantity " + unplaced.stripTrailingZeros().toPlainString()
                    + " of client order " + client.getOrderId());
        }
        if (command.getPrice() != null && command.getPrice().signum() <= 0) {
            return refuse(context, "price must be positive"); // SPEC-0102 AC-6
        }
        OrdType ordType = command.getOrdType() != null ? OrdType.valueOf(command.getOrdType().name()) : client.getOrdType();
        String typeProblem = ClientLimit.typeProblem(client, ordType);
        if (typeProblem != null) {
            return refuse(context, typeProblem);
        }
        BigDecimal price = command.getPrice() != null ? command.getPrice() : client.getPrice();
        if (ordType == OrdType.LIMIT && price == null) {
            return refuse(context, "a limit market order needs a price");
        }
        String priceProblem = ClientLimit.priceProblem(client, price);
        if (priceProblem != null) {
            return refuse(context, priceProblem);
        }
        if (command.getTimeInForce() == org.omslab.common.model.cmd.TimeInForce.GOOD_TILL_CANCEL
                || command.getTimeInForce() == null
                        && client.getTimeInForce() == org.omslab.common.model.TimeInForce.GOOD_TILL_CANCEL) {
            // GTC is withdrawn (SPEC-0093 AC-4): the same refusal as on create, also when the market
            // order would inherit it from a GTC client order left from before.
            return refuse(context, org.omslab.core.service.command.tasks.ValidateOrderTask.GTC_NOT_SUPPORTED);
        }
        return TaskResult.success(getName(), "Placement of " + qty + " fits the unplaced quantity " + unplaced);
    }

    private TaskResult refuse(OrderTaskContext context, String message) {
        log.debug("Placement refused: {}", message);
        context.markValidationFailed(message);
        return TaskResult.failed(getName(), message);
    }
}
