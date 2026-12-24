package org.example.oms.service.place.tasks;

import java.time.Clock;
import java.time.Instant;

import org.example.common.model.Leg;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.OrderPlaceCmd;
import org.example.common.orchestration.Task;
import org.example.common.orchestration.TaskResult;
import org.example.common.util.OrderIds;
import org.example.oms.model.OrderTaskContext;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.endofday.ExpireTimePolicy;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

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
@Slf4j
@RequiredArgsConstructor
public class BuildMarketOrderTask implements Task<OrderTaskContext> {

    private final OrderRepository orders;
    private final ExpireTimePolicy expireTimePolicy;
    private final Clock clock;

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
        String orderId = OrderIds.next(); // SPEC-0087
        // Its own time in force gives its own expire time, but never later than the client order's: a
        // market order cannot outlive what it works (SPEC-0093 F7). A GTD one expires with the client
        // order, since OrderPlaceCmd carries no expire time. Without its own time in force it takes the
        // client's time in force and expire time unchanged (SPEC-0089).
        Instant receivedAt = context.getReceivedTime() != null ? context.getReceivedTime() : clock.instant();
        Instant clientExpireTime = client.getExpireTime();
        String exDestination = command.getExDestination() != null ? command.getExDestination() : client.getExDestination();
        TimeInForce timeInForce;
        Instant expireTime;
        if (command.getTimeInForce() == null) {
            timeInForce = client.getTimeInForce();
            expireTime = clientExpireTime;
        } else {
            timeInForce = TimeInForce.valueOf(command.getTimeInForce().name());
            if (timeInForce == TimeInForce.GOOD_TILL_DATE) {
                expireTime = clientExpireTime;
            } else {
                Instant own = expireTimePolicy.expireTimeFor(timeInForce, null, receivedAt,
                        orderId, exDestination, client.getSecurityExchange()); // its own venue (SPEC-0104)
                expireTime = clientExpireTime != null && clientExpireTime.isBefore(own) ? clientExpireTime : own;
            }
        }
        if (expireTime == null || !expireTime.isAfter(receivedAt)) {
            String message = "expireTime of client order " + client.getOrderId() + " is "
                    + (clientExpireTime != null ? clientExpireTime : "missing") + ": the market order would expire at once";
            log.debug("Placement refused: {}", message);
            context.markValidationFailed(message);
            return TaskResult.failed(getName(), message);
        }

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
                .expireTime(expireTime)
                // the command's, or the client's
                .ordType(ordType)
                // A market order carries no limit price (design D17).
                .price(ordType == OrdType.MARKET ? null : command.getPrice() != null ? command.getPrice() : client.getPrice())
                .timeInForce(timeInForce)
                .exDestination(exDestination)
                .build();

        context.setOrder(market);
        context.setGeneratedOrderId(orderId);
        context.put("orderId", orderId);
        return TaskResult.success(getName(), "Market order " + orderId + " built from " + client.getOrderId());
    }
}
