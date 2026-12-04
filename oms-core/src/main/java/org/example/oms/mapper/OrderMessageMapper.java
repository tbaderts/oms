package org.example.oms.mapper;

import org.example.common.model.Order;
import org.example.common.model.msg.CancelState;
import org.example.common.model.msg.ExecInst;
import org.example.common.model.msg.HandlInst;
import org.example.common.model.msg.OrdType;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.PositionEffect;
import org.example.common.model.msg.PriceType;
import org.example.common.model.msg.SecurityIDSource;
import org.example.common.model.msg.Side;
import org.example.common.model.msg.State;
import org.example.common.model.msg.TimeInForce;
import org.example.oms.service.notice.OrderNotices;
import org.springframework.stereotype.Component;

/**
 * Maps JPA Order entity to Avro OrderMessage for Kafka publishing.
 */
@Component
public class OrderMessageMapper {

    /**
     * Converts a JPA Order entity to an Avro OrderMessage.
     *
     * @param order the JPA order entity
     * @param eventId the order's event-log version this message represents
     * @return the Avro OrderMessage
     */
    public OrderMessage toOrderMessage(Order order, long eventId) {
        if (order == null) {
            return null;
        }

        return OrderMessage.newBuilder()
                .setOrderId(order.getOrderId())
                .setParentOrderId(order.getParentOrderId())
                .setRootOrderId(rootOrderIdOf(order))
                .setSessionId(order.getSessionId())
                .setClOrdId(order.getClOrdId())
                .setSendingTime(order.getSendingTime())
                .setAccount(order.getAccount())
                .setOrigClOrdId(order.getOrigClOrdId())
                .setExecInst(mapExecInst(order.getExecInst()))
                .setHandlInst(mapHandlInst(order.getHandlInst()))
                .setSecurityIDSource(mapSecurityIdSource(order.getSecurityIdSource()))
                .setOrderQty(order.getOrderQty())
                .setCashOrderQty(order.getCashOrderQty())
                // Fill progress. Without these the blotter's live updates blanked out the
                // quantities it had just loaded from the snapshot API.
                .setCumQty(order.getCumQty())
                .setLeavesQty(order.getLeavesQty())
                .setPositionEffect(mapPositionEffect(order.getPositionEffect()))
                .setSecurityDesc(order.getSecurityDesc())
                .setMaturityMonthYear(order.getMaturityMonthYear())
                .setStrikePrice(order.getStrikePrice())
                .setPriceType(mapPriceType(order.getPriceType()))
                .setPutOrCall(order.getPutOrCall())
                .setUnderlyingSecurityType(order.getUnderlyingSecurityType())
                .setOrdType(mapOrdType(order.getOrdType()))
                .setPrice(order.getPrice())
                .setStopPx(order.getStopPx())
                .setSecurityId(order.getSecurityId())
                .setSide(mapSide(order.getSide()))
                .setSymbol(order.getSymbol())
                .setTimeInForce(mapTimeInForce(order.getTimeInForce()))
                .setTransactTime(order.getTransactTime())
                .setExDestination(order.getExDestination())
                .setSettlCurrency(order.getSettlCurrency())
                .setExpireTime(order.getExpireTime())
                .setSecurityExchange(order.getSecurityExchange())
                .setText(order.getText())
                .setRejectReason(order.getRejectReason())
                // Deprecated, always null (SPEC-0089); it has no default, so the builder needs it set.
                .setTifTimestamp(null)
                .setState(mapState(order.getState()))
                .setCancelState(mapCancelState(order.getCancelState()))
                // SLA checkpoints, so downstream analytics can compute latency without joining back
                // to the order table. These are timestamp-micros in the schema; the business
                // timestamps above are millis and would truncate what they measure.
                .setOrderReceivedTime(order.getOrderReceivedTime())
                .setAckTime(order.getAckTime())
                .setMarketSendTime(order.getMarketSendTime())
                .setMarketAckTime(order.getMarketAckTime())
                // Per-order sequence, not the database primary key. The key never changes, so every
                // message for an order used to carry an identical eventId and consumers had no way
                // to deduplicate a redelivery or order two updates against each other.
                .setEventId(eventId)
                // The order's leg, and how much of a client order is placed (SPEC-0022). The
                // exchange simulator works MKT orders only.
                .setLeg(order.getLeg() != null ? order.getLeg().name() : null)
                .setPlaceQty(order.getPlaceQty())
                .setAvgPx(order.getAvgPx())
                // The venue replace request: what a pending replace asks for (SPEC-0023).
                .setPendingOrderQty(order.getPendingOrderQty())
                .setPendingPrice(order.getPendingPrice())
                // What the OMS recorded about the order (SPEC-0094): always a list, empty for none.
                .setNotices(OrderNotices.orEmpty(order.getNotices()).stream()
                        .map(OrderMessageMapper::mapNotice)
                        .toList())
                .build();
    }

    private static org.example.common.model.msg.OrderNotice mapNotice(org.example.common.model.OrderNotice notice) {
        return new org.example.common.model.msg.OrderNotice(
                notice.type(),
                org.example.common.model.msg.NoticeSeverity.valueOf(notice.severity().name()),
                notice.text(),
                notice.time());
    }

    private ExecInst mapExecInst(org.example.common.model.ExecInst value) {
        return value == null ? null : ExecInst.valueOf(value.name());
    }

    private HandlInst mapHandlInst(org.example.common.model.HandlInst value) {
        return value == null ? null : HandlInst.valueOf(value.name());
    }

    private SecurityIDSource mapSecurityIdSource(org.example.common.model.SecurityIdSource value) {
        return value == null ? null : SecurityIDSource.valueOf(value.name());
    }

    private PositionEffect mapPositionEffect(org.example.common.model.PositionEffect value) {
        return value == null ? null : PositionEffect.valueOf(value.name());
    }

    private PriceType mapPriceType(org.example.common.model.PriceType value) {
        return value == null ? null : PriceType.valueOf(value.name());
    }

    /**
     * The root of the order's tree, or the order itself when it has none. Every outbound message
     * publishes this as rootOrderId and uses it as its Kafka key, so all records of one tree share a
     * partition.
     */
    public static String rootOrderIdOf(Order order) {
        return order.getRootOrderId() != null ? order.getRootOrderId() : order.getOrderId();
    }

    static OrdType mapOrdType(org.example.common.model.OrdType value) {
        return value == null ? null : OrdType.valueOf(value.name());
    }

    static Side mapSide(org.example.common.model.Side value) {
        return value == null ? null : Side.valueOf(value.name());
    }

    private TimeInForce mapTimeInForce(org.example.common.model.TimeInForce value) {
        return value == null ? null : TimeInForce.valueOf(value.name());
    }

    static State mapState(org.example.common.model.State value) {
        return value == null ? null : State.valueOf(value.name());
    }

    private CancelState mapCancelState(org.example.common.model.CancelState value) {
        return value == null ? null : CancelState.valueOf(value.name());
    }
}
