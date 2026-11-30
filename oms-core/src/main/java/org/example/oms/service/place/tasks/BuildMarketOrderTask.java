package org.example.oms.service.place.tasks;

import java.util.UUID;

import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Builds the market order a placement creates (SPEC-0022) and makes it the context's order, so the
 * create tasks that follow set its state, save it and record its NEW_ORDER.
 *
 * <p>It takes its client order's identity: side, instrument, account and session, so it can never
 * trade anything else. The command may give it another order type, price, time in force or venue;
 * otherwise those are the client's. It starts with none of the client's progress. Its clOrdId is the
 * client's with the child's number, counted under the root lock; the (session, clOrdId) key backs it.
 */
@Component
@RequiredArgsConstructor
public class BuildMarketOrderTask implements Task<OrderTaskContext> {

    private final OrderRepository orders;

    @Override
    public TaskResult execute(OrderTaskContext context) {
        OrderPlaceCmd command = (OrderPlaceCmd) context.getCommand();
        Order client = context.<Order>get(PlaceOrderTask.CLIENT).orElseThrow();
        // The next child number whose clOrdId the session does not hold yet: another order may already
        // hold a suffix, and a taken one would refuse this placement and every later one (design D16).
        long number = orders.countByParentOrderId(client.getOrderId()) + 1;
        while (orders.existsBySessionIdAndClOrdId(client.getSessionId(), client.getClOrdId() + "-" + number)) {
            number++;
        }
        OrdType ordType = command.getOrdType() != null ? OrdType.valueOf(command.getOrdType().name()) : client.getOrdType();
        String orderId = "ORD-" + UUID.randomUUID();

        Order market = Order.builder()
                .orderId(orderId)
                .leg(Leg.MKT)
                .parentOrderId(client.getOrderId())
                .rootOrderId(client.getRootOrderId() != null ? client.getRootOrderId() : client.getOrderId())
                .clOrdId(client.getClOrdId() + "-" + number)
                .orderQty(command.getOrderQty())
                // the client's identity
                .sessionId(client.getSessionId())
                .account(client.getAccount())
                .side(client.getSide())
                .symbol(client.getSymbol())
                .securityId(client.getSecurityId())
                .securityIdSource(client.getSecurityIdSource())
                .securityExchange(client.getSecurityExchange())
                .securityDesc(client.getSecurityDesc())
                .securityType(client.getSecurityType())
                .maturityMonthYear(client.getMaturityMonthYear())
                .strikePrice(client.getStrikePrice())
                .putOrCall(client.getPutOrCall())
                .underlyingSecurityType(client.getUnderlyingSecurityType())
                .settlCurrency(client.getSettlCurrency())
                .handlInst(client.getHandlInst())
                .execInst(client.getExecInst())
                .priceType(client.getPriceType())
                .positionEffect(client.getPositionEffect())
                .stopPx(client.getStopPx())
                .expireTime(client.getExpireTime())
                // the command's, or the client's
                .ordType(ordType)
                // A market order carries no limit price (design D17).
                .price(ordType == OrdType.MARKET ? null : command.getPrice() != null ? command.getPrice() : client.getPrice())
                .timeInForce(command.getTimeInForce() != null
                        ? TimeInForce.valueOf(command.getTimeInForce().name())
                        : client.getTimeInForce())
                .exDestination(command.getExDestination() != null ? command.getExDestination() : client.getExDestination())
                .build();

        context.setOrder(market);
        context.setGeneratedOrderId(orderId);
        context.put("orderId", orderId);
        return TaskResult.success(getName(), "Market order " + orderId + " built from " + client.getOrderId());
    }

    @Override
    public int getOrder() {
        return 200;
    }
}
