package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Function;

import org.example.common.model.CancelState;
import org.example.common.model.Execution;
import org.example.common.model.ExecutionStatus;
import org.example.common.model.OrdType;
import org.example.common.model.Order;
import org.example.common.model.Side;
import org.example.common.model.State;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.security.AccountEntitlement;
import org.example.oms.service.ExecutionQueryService;
import org.example.oms.service.OrderQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0170 AC-1: the search on PostgreSQL gives the expected answer for every case of
 * {@code filters/filter-cases.json}, which oms-streaming-service's FilterCasesTest runs against the live
 * filter. The rows are rolled back after each test.
 */
@Transactional
class FilterCasesIntegrationTest extends AbstractKafkaOffIntegrationTest {

    private static final int SIZE = 500;

    @Autowired OrderRepository orderRepository;
    @Autowired ExecutionRepository executionRepository;
    @Autowired OrderQueryService orders;
    @Autowired ExecutionQueryService executions;

    @Test
    void theSearchAnswersEveryCaseForOrders() throws IOException {
        JsonNode cases = cases().path("orders");
        cases.path("rows").forEach(row -> orderRepository.save(order(row)));

        assertEveryCase(cases, (filters, row) -> orders.search(filters, 0, SIZE, null, AccountEntitlement.ALL)
                .orders().stream().anyMatch(o -> o.getOrderId().equals(text(row, "orderId"))));
    }

    @Test
    void theSearchAnswersEveryCaseForExecutions() throws IOException {
        JsonNode cases = cases().path("executions");
        cases.path("rows").forEach(row -> executionRepository.save(execution(row)));

        assertEveryCase(cases, (filters, row) -> executions.search(filters, 0, SIZE, null, AccountEntitlement.ALL)
                .stream().anyMatch(e -> e.getOrderId().equals(text(row, "orderId")) && e.getExecId().equals(text(row, "execId"))));
    }

    private static void assertEveryCase(JsonNode section, BiPredicate<Map<String, List<String>>, JsonNode> found) {
        List<String> wrong = new ArrayList<>();
        for (JsonNode c : section.path("cases")) {
            boolean expected = c.path("matches").asBoolean();
            if (found.test(filters(c.path("where")), section.path("rows").path(c.path("row").asString())) != expected) {
                wrong.add(c.toString());
            }
        }
        assertEquals(List.of(), wrong, "cases the search answers wrongly");
    }

    /** The conditions as the request parameters of the query API. */
    private static Map<String, List<String>> filters(JsonNode where) {
        Map<String, List<String>> filters = new LinkedHashMap<>();
        for (JsonNode condition : where) {
            String op = condition.path(1).asString();
            String key = condition.path(0).asString() + (op.equals("EQ") ? "" : "__" + op.toLowerCase(Locale.ROOT));
            String value = condition.path(2).asString() + (op.equals("BETWEEN") ? "," + condition.path(3).asString() : "");
            filters.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        }
        return filters;
    }

    private static Order order(JsonNode row) {
        return Order.builder()
                .orderId(text(row, "orderId"))
                .rootOrderId(text(row, "rootOrderId"))
                .parentOrderId(text(row, "parentOrderId"))
                .clOrdId(text(row, "clOrdId"))
                .account(text(row, "account"))
                .symbol(text(row, "symbol"))
                .securityId(text(row, "securityId"))
                .price(value(row, "price", BigDecimal::new))
                .orderQty(value(row, "orderQty", BigDecimal::new))
                .cashOrderQty(value(row, "cashOrderQty", BigDecimal::new))
                .sendingTime(value(row, "sendingTime", Instant::parse))
                .transactTime(value(row, "transactTime", Instant::parse))
                .expireTime(value(row, "expireTime", Instant::parse))
                .side(value(row, "side", Side::valueOf))
                .ordType(value(row, "ordType", OrdType::valueOf))
                .state(value(row, "state", State::valueOf))
                .cancelState(value(row, "cancelState", CancelState::valueOf))
                .build();
    }

    /** The stored row; {@code published} is what the bust's Kafka record shows and is not stored. */
    private static Execution execution(JsonNode row) {
        return Execution.builder()
                .execId(text(row, "execId"))
                .orderId(text(row, "orderId"))
                .rootOrderId(text(row, "rootOrderId"))
                .symbol(text(row, "symbol"))
                .securityId(text(row, "securityId"))
                .execType(text(row, "execType"))
                .lastMkt(text(row, "lastMkt"))
                .lastQty(value(row, "lastQty", BigDecimal::new))
                .lastPx(value(row, "lastPx", BigDecimal::new))
                .cumQty(value(row, "cumQty", BigDecimal::new))
                .leavesQty(value(row, "leavesQty", BigDecimal::new))
                .avgPx(value(row, "avgPx", BigDecimal::new))
                .transactTime(value(row, "transactTime", Instant::parse))
                .status(value(row, "status", ExecutionStatus::valueOf))
                .build();
    }

    private static String text(JsonNode row, String field) {
        return value(row, field, Function.identity());
    }

    private static <T> T value(JsonNode row, String field, Function<String, T> parse) {
        return row.has(field) ? parse.apply(row.path(field).asString()) : null;
    }

    private static JsonNode cases() throws IOException {
        try (InputStream in = FilterCasesIntegrationTest.class.getResourceAsStream("/filters/filter-cases.json")) {
            return JsonMapper.builder().build().readTree(in);
        }
    }
}
