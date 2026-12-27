package org.example.streaming.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;

import org.example.common.model.msg.CancelState;
import org.example.common.model.msg.Execution;
import org.example.common.model.msg.OrdType;
import org.example.common.model.msg.OrderMessage;
import org.example.common.model.msg.Side;
import org.example.common.model.msg.State;
import org.example.common.model.msg.StoredExecutionValues;
import org.example.streaming.mapper.ExecutionMessageMapper;
import org.example.streaming.mapper.OrderMessageMapper;
import org.example.streaming.model.ExecutionEvent;
import org.example.streaming.model.FilterCondition;
import org.example.streaming.model.FilterCondition.Operator;
import org.example.streaming.model.StreamFilter;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0170 AC-1: the live filter gives the expected answer for every case of
 * {@code filters/filter-cases.json}, which oms-core's FilterCasesIntegrationTest runs against the search on
 * PostgreSQL. The rows come as they do live: as Kafka messages, through the mappers.
 */
class FilterCasesTest {

    private final FilterService service = new FilterService();

    @Test
    void theLiveFilterAnswersEveryCaseForOrders() throws IOException {
        OrderMessageMapper mapper = new OrderMessageMapper();
        assertEveryCase(cases().path("orders"), (filter, row) ->
                service.createOrderEventPredicate(filter).test(mapper.toOrderEvent(order(row), "UPDATE")));
    }

    @Test
    void theLiveFilterAnswersEveryCaseForExecutions() throws IOException {
        ExecutionMessageMapper mapper = new ExecutionMessageMapper();
        assertEveryCase(cases().path("executions"), (filter, row) ->
                service.createExecutionEventPredicate(filter).test(ExecutionEvent.builder()
                        .eventType("NEW").execution(mapper.toExecutionDto(execution(row))).build()));
    }

    private static void assertEveryCase(JsonNode section, BiPredicate<StreamFilter, JsonNode> matches) {
        List<String> wrong = new ArrayList<>();
        for (JsonNode c : section.path("cases")) {
            boolean expected = c.path("matches").asBoolean();
            if (matches.test(filter(c.path("where")), section.path("rows").path(c.path("row").asString())) != expected) {
                wrong.add(c.toString());
            }
        }
        assertEquals(List.of(), wrong, "cases the live filter answers wrongly");
    }

    private static StreamFilter filter(JsonNode where) {
        List<FilterCondition> conditions = new ArrayList<>();
        for (JsonNode c : where) {
            conditions.add(FilterCondition.builder()
                    .field(c.path(0).asString())
                    .operator(Operator.valueOf(c.path(1).asString()))
                    .value(c.path(2).asString())
                    .value2(c.has(3) ? c.path(3).asString() : null)
                    .build());
        }
        return StreamFilter.and(conditions.toArray(FilterCondition[]::new));
    }

    private static OrderMessage order(JsonNode row) {
        OrderMessage m = new OrderMessage();
        m.setOrderId(text(row, "orderId"));
        m.setRootOrderId(text(row, "rootOrderId"));
        m.setParentOrderId(text(row, "parentOrderId"));
        m.setClOrdId(text(row, "clOrdId"));
        m.setAccount(text(row, "account"));
        m.setSymbol(text(row, "symbol"));
        m.setSecurityId(text(row, "securityId"));
        m.setPrice(number(row, "price"));
        m.setOrderQty(number(row, "orderQty"));
        m.setCashOrderQty(number(row, "cashOrderQty"));
        m.setSendingTime(time(row, "sendingTime"));
        m.setTransactTime(time(row, "transactTime"));
        m.setExpireTime(time(row, "expireTime"));
        m.setSide(value(row, "side", Side::valueOf));
        m.setOrdType(value(row, "ordType", OrdType::valueOf));
        m.setState(value(row, "state", State::valueOf));
        m.setCancelState(value(row, "cancelState", CancelState::valueOf));
        return m;
    }

    /** A fill, or with {@code published} its bust: the record shows those values and names the stored ones. */
    private static Execution execution(JsonNode row) {
        JsonNode published = row.path("published");
        JsonNode shown = published.isMissingNode() ? row : published;
        Execution m = new Execution();
        m.setExecId(text(row, "execId"));
        m.setOrderId(text(row, "orderId"));
        m.setRootOrderId(text(row, "rootOrderId"));
        m.setSymbol(text(row, "symbol"));
        m.setSecurityId(text(row, "securityId"));
        m.setLastMkt(text(row, "lastMkt"));
        m.setLastQty(number(row, "lastQty"));
        m.setLastPx(number(row, "lastPx"));
        m.setTransactTime(time(row, "transactTime"));
        m.setExecType(text(shown, "execType"));
        m.setCumQty(number(shown, "cumQty"));
        m.setLeavesQty(number(shown, "leavesQty"));
        m.setAvgPx(number(shown, "avgPx"));
        if (!published.isMissingNode()) {
            m.setExecRefId(m.getExecId());
            m.setStored(new StoredExecutionValues(text(row, "execType"), number(row, "cumQty"),
                    number(row, "leavesQty"), number(row, "avgPx")));
        }
        return m;
    }

    private static String text(JsonNode row, String field) {
        return value(row, field, Function.identity());
    }

    /** Eight decimals, as in the Avro schema. */
    private static BigDecimal number(JsonNode row, String field) {
        return value(row, field, raw -> new BigDecimal(raw).setScale(8, RoundingMode.UNNECESSARY));
    }

    /** Milliseconds, as in the Avro schema. */
    private static Instant time(JsonNode row, String field) {
        return value(row, field, raw -> Instant.parse(raw).truncatedTo(ChronoUnit.MILLIS));
    }

    private static <T> T value(JsonNode row, String field, Function<String, T> parse) {
        return row.has(field) ? parse.apply(row.path(field).asString()) : null;
    }

    static JsonNode cases() throws IOException {
        try (InputStream in = FilterCasesTest.class.getResourceAsStream("/filters/filter-cases.json")) {
            return JsonMapper.builder().build().readTree(in);
        }
    }
}
