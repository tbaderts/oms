package org.example.streaming.service;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.example.common.model.query.CancelState;
import org.example.common.model.query.ExecutionStatus;
import org.example.common.model.query.OrdType;
import org.example.common.model.query.Side;
import org.example.common.model.query.State;
import org.example.streaming.model.ExecutionDto;
import org.example.streaming.model.FilterCondition.Operator;
import org.example.streaming.model.OrderDto;

/**
 * The fields a stream can be filtered on (SPEC-0170): those that oms-core's metamodel offers, which its
 * search filters on too, and a fill's {@code rootOrderId}. {@code filters/filter-cases.json} in
 * oms-contracts lists them, and both services test their list against it.
 *
 * <p>Left out although the search knows them: a fill's {@code orderVersion}, because a bust publishes a new
 * one while the stored fill keeps its own; and fields the stream does not carry.
 */
final class FilterFields {

    /** How a field is compared, and the operators that go with it. */
    enum Kind {
        TEXT(EnumSet.of(Operator.EQ, Operator.LIKE)),
        NUMBER(EnumSet.of(Operator.EQ, Operator.GT, Operator.GTE, Operator.LT, Operator.LTE, Operator.BETWEEN)),
        TIME(NUMBER.operators),
        ENUM(EnumSet.of(Operator.EQ, Operator.IN));

        private final Set<Operator> operators;

        Kind(Set<Operator> operators) {
            this.operators = operators;
        }

        Set<Operator> operators() {
            return operators;
        }
    }

    /**
     * One field of a row.
     *
     * @param values the values an enum field can have; empty for the other kinds
     */
    record Field<T>(Kind kind, List<String> values, Function<T, ?> read) {}

    static final Map<String, Field<OrderDto>> ORDERS = orders();
    static final Map<String, Field<ExecutionDto>> EXECUTIONS = executions();

    private FilterFields() {}

    private static Map<String, Field<OrderDto>> orders() {
        Map<String, Field<OrderDto>> fields = new LinkedHashMap<>();
        fields.put("orderId", field(Kind.TEXT, OrderDto::getOrderId));
        fields.put("rootOrderId", field(Kind.TEXT, OrderDto::getRootOrderId));
        fields.put("parentOrderId", field(Kind.TEXT, OrderDto::getParentOrderId));
        fields.put("clOrdId", field(Kind.TEXT, OrderDto::getClOrdId));
        fields.put("account", field(Kind.TEXT, OrderDto::getAccount));
        fields.put("symbol", field(Kind.TEXT, OrderDto::getSymbol));
        fields.put("securityId", field(Kind.TEXT, OrderDto::getSecurityId));
        fields.put("price", field(Kind.NUMBER, OrderDto::getPrice));
        fields.put("orderQty", field(Kind.NUMBER, OrderDto::getOrderQty));
        fields.put("cashOrderQty", field(Kind.NUMBER, OrderDto::getCashOrderQty));
        fields.put("sendingTime", field(Kind.TIME, OrderDto::getSendingTime));
        fields.put("transactTime", field(Kind.TIME, OrderDto::getTransactTime));
        fields.put("expireTime", field(Kind.TIME, OrderDto::getExpireTime));
        fields.put("side", field(Side.values(), Side::getValue, OrderDto::getSide));
        fields.put("ordType", field(OrdType.values(), OrdType::getValue, OrderDto::getOrdType));
        fields.put("state", field(State.values(), State::getValue, OrderDto::getState));
        fields.put("cancelState", field(CancelState.values(), CancelState::getValue, OrderDto::getCancelState));
        return Map.copyOf(fields);
    }

    private static Map<String, Field<ExecutionDto>> executions() {
        Map<String, Field<ExecutionDto>> fields = new LinkedHashMap<>();
        fields.put("execId", field(Kind.TEXT, ExecutionDto::getExecId));
        fields.put("orderId", field(Kind.TEXT, ExecutionDto::getOrderId));
        // An order's detail follows its whole tree's fills (SPEC-0128)
        fields.put("rootOrderId", field(Kind.TEXT, ExecutionDto::getRootOrderId));
        fields.put("symbol", field(Kind.TEXT, ExecutionDto::getSymbol));
        fields.put("securityId", field(Kind.TEXT, ExecutionDto::getSecurityId));
        fields.put("execType", field(Kind.TEXT, stored(ExecutionDto.Stored::execType, ExecutionDto::getExecType)));
        fields.put("lastMkt", field(Kind.TEXT, ExecutionDto::getLastMkt));
        fields.put("lastQty", field(Kind.NUMBER, ExecutionDto::getLastQty));
        fields.put("lastPx", field(Kind.NUMBER, ExecutionDto::getLastPx));
        fields.put("cumQty", field(Kind.NUMBER, stored(ExecutionDto.Stored::cumQty, ExecutionDto::getCumQty)));
        fields.put("leavesQty", field(Kind.NUMBER, stored(ExecutionDto.Stored::leavesQty, ExecutionDto::getLeavesQty)));
        fields.put("avgPx", field(Kind.NUMBER, stored(ExecutionDto.Stored::avgPx, ExecutionDto::getAvgPx)));
        fields.put("transactTime", field(Kind.TIME, ExecutionDto::getTransactTime));
        fields.put("status", field(ExecutionStatus.values(), ExecutionStatus::getValue, ExecutionDto::getStatus));
        return Map.copyOf(fields);
    }

    private static <T> Field<T> field(Kind kind, Function<T, ?> read) {
        return new Field<>(kind, List.of(), read);
    }

    private static <T, E> Field<T> field(E[] values, Function<E, String> name, Function<T, String> read) {
        return new Field<>(Kind.ENUM, Arrays.stream(values).map(name).toList(), read);
    }

    /** The value a taken-off fill was stored with, which the search answers with; else the one shown. */
    private static Function<ExecutionDto, Object> stored(
            Function<ExecutionDto.Stored, ?> stored, Function<ExecutionDto, ?> shown) {
        return fill -> fill.getStored() != null ? stored.apply(fill.getStored()) : shown.apply(fill);
    }
}
