package org.example.streaming.service;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.function.Predicate;

import org.example.streaming.model.FilterCondition;
import org.example.streaming.model.FilterCondition.Operator;
import org.example.streaming.model.OrderDto;
import org.example.streaming.model.OrderEvent;
import org.example.streaming.model.StreamFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for FilterService.
 * 
 * <p>Tests filter operators that match the OMS Query API format:
 * EQ, LIKE, GT, GTE, LT, LTE, BETWEEN
 */
class FilterServiceTest {

    private FilterService filterService;

    @BeforeEach
    void setUp() {
        filterService = new FilterService();
    }

    /** SPEC-0128 AC-8: a fill of a child order matches a filter on its root order, not on another. */
    @Test
    void filtersExecutionsOnRootOrderId() {
        org.example.streaming.model.ExecutionDto fill = org.example.streaming.model.ExecutionDto.builder()
                .execId("F1").orderId("ORD-1-C1").rootOrderId("ORD-1").build();
        var event = org.example.streaming.model.ExecutionEvent.builder().eventType("NEW").execution(fill).build();

        assertTrue(filterService.createExecutionEventPredicate(StreamFilter.eq("rootOrderId", "ORD-1")).test(event));
        assertFalse(filterService.createExecutionEventPredicate(StreamFilter.eq("rootOrderId", "ORD-2")).test(event));
    }

    @Test
    void testNullFilterReturnsTrue() {
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(null);
        
        OrderEvent event = createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100));
        assertTrue(predicate.test(event));
    }

    @Test
    void testEmptyFilterReturnsTrue() {
        StreamFilter filter = StreamFilter.builder()
                .filters(List.of())
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        OrderEvent event = createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100));
        assertTrue(predicate.test(event));
    }

    @Test
    void testEqOperator() {
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("symbol")
                                .operator(Operator.EQ)
                                .value("AAPL")
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("MSFT", "BUY", "LIVE", BigDecimal.valueOf(100))));
    }

    @Test
    void testEqOperatorUsingHelper() {
        StreamFilter filter = StreamFilter.eq("symbol", "AAPL");
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("MSFT", "BUY", "LIVE", BigDecimal.valueOf(100))));
    }

    @Test
    void testLikeOperator() {
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("symbol")
                                .operator(Operator.LIKE)
                                .value("AP")
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("MSFT", "BUY", "LIVE", BigDecimal.valueOf(100))));
    }

    @Test
    void testGtOperator() {
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("orderQty")
                                .operator(Operator.GT)
                                .value("50")
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(50))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(25))));
    }

    @Test
    void testGteOperator() {
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("orderQty")
                                .operator(Operator.GTE)
                                .value("50")
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(50))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(25))));
    }

    @Test
    void testLtOperator() {
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("orderQty")
                                .operator(Operator.LT)
                                .value("100")
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(50))));
    }

    @Test
    void testLteOperator() {
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("orderQty")
                                .operator(Operator.LTE)
                                .value("100")
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(50))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(150))));
    }

    @Test
    void testBetweenOperator() {
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("orderQty")
                                .operator(Operator.BETWEEN)
                                .value("50")
                                .value2("150")
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(50))));
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(150))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(25))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(200))));
    }

    @Test
    void testAndLogicalOperator() {
        StreamFilter filter = StreamFilter.and(
                FilterCondition.eq("symbol", "AAPL"),
                FilterCondition.eq("side", "BUY")
        );
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "SELL", "LIVE", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("MSFT", "BUY", "LIVE", BigDecimal.valueOf(100))));
    }

    /** SPEC-0170 AC-7: the search has no OR, so a snapshot could not be answered alike. */
    @Test
    void refusesOrOverSeveralConditions() {
        StreamFilter one = StreamFilter.eq("symbol", "AAPL");
        one.setLogicalOperator(StreamFilter.LogicalOperator.OR);
        StreamFilter two = StreamFilter.and(FilterCondition.eq("symbol", "AAPL"), FilterCondition.eq("symbol", "MSFT"));
        two.setLogicalOperator(StreamFilter.LogicalOperator.OR);

        assertTrue(filterService.createOrderEventPredicate(one)
                .test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.TEN)), "one condition: OR means nothing");
        assertRefused(two, "Filter not accepted: OR: conditions can only be combined with AND");
    }

    @Test
    void refusesAFieldThatCannotBeFiltered() {
        // unknown; known to the stream only; not named
        assertRefused(StreamFilter.eq("colour", "red"),
                "Filter not accepted: colour EQ \"red\": not a field that can be filtered");
        assertRefused(StreamFilter.eq("text", "note"),
                "Filter not accepted: text EQ \"note\": not a field that can be filtered");
        assertRefused(StreamFilter.eq(null, "x"), "Filter not accepted:  EQ \"x\": not a field that can be filtered");
        assertRefused(StreamFilter.builder().filters(java.util.Arrays.asList((FilterCondition) null)).build(),
                "Filter not accepted: an empty condition: not a field that can be filtered");
        // A bust publishes a new version while the stored fill keeps its own
        FilterRefusedException refused = assertThrows(FilterRefusedException.class,
                () -> filterService.createExecutionEventPredicate(StreamFilter.eq("orderVersion", "3")));
        assertEquals("Filter not accepted: orderVersion EQ \"3\": not a field that can be filtered", refused.getMessage());
    }

    @Test
    void refusesAnOperatorTheFieldDoesNotHave() {
        assertRefused(StreamFilter.and(FilterCondition.like("orderQty", "10")),
                "Filter not accepted: orderQty LIKE \"10\": operator not available for this field");
        assertRefused(StreamFilter.and(FilterCondition.like("transactTime", "2026")),
                "Filter not accepted: transactTime LIKE \"2026\": operator not available for this field");
        assertRefused(StreamFilter.and(FilterCondition.like("side", "B")),
                "Filter not accepted: side LIKE \"B\": operator not available for this field");
        assertRefused(StreamFilter.and(FilterCondition.between("symbol", "A", "B")),
                "Filter not accepted: symbol BETWEEN \"A\" and \"B\": operator not available for this field");
    }

    @Test
    void refusesAnUnreadableValue() {
        assertRefused(StreamFilter.eq("orderQty", "ten"), "Filter not accepted: orderQty EQ \"ten\": not a number");
        assertRefused(StreamFilter.and(FilterCondition.between("price", "1", "x")),
                "Filter not accepted: price BETWEEN \"1\" and \"x\": not a number");
        assertRefused(StreamFilter.eq("transactTime", "today"), "Filter not accepted: transactTime EQ \"today\": not a time");
        assertRefused(StreamFilter.eq("side", "buy"),
                "Filter not accepted: side EQ \"buy\": not one of BUY, SELL, SELL_SHORT, SUBSCRIBE, REDEEM");
    }

    @Test
    void refusesAMissingValue() {
        assertRefused(StreamFilter.eq("symbol", null), "Filter not accepted: symbol EQ \"\": no value");
        assertRefused(StreamFilter.eq("symbol", " "), "Filter not accepted: symbol EQ \" \": no value");
        assertRefused(StreamFilter.eq("side", ""), "Filter not accepted: side EQ \"\": no value");
        assertRefused(StreamFilter.eq("orderQty", ""), "Filter not accepted: orderQty EQ \"\": no value");
        assertRefused(StreamFilter.and(FilterCondition.between("price", "", null)),
                "Filter not accepted: price BETWEEN \"\": no value");
    }

    /** The message goes to the client and into the log: one line, and not as long as the client likes. */
    @Test
    void aRefusalShowsLongAndMultiLineValuesShortened() {
        assertRefused(StreamFilter.eq("orderQty", "a\nb" + "x".repeat(200)),
                "Filter not accepted: orderQty EQ \"a b" + "x".repeat(47) + "…\": not a number");
    }

    private void assertRefused(StreamFilter filter, String message) {
        assertEquals(message, assertThrows(FilterRefusedException.class,
                () -> filterService.createOrderEventPredicate(filter)).getMessage());
    }

    @Test
    void testMultipleFiltersWithDifferentOperators() {
        StreamFilter filter = StreamFilter.and(
                FilterCondition.eq("symbol", "AAPL"),
                FilterCondition.builder()
                        .field("orderQty")
                        .operator(Operator.GTE)
                        .value("100")
                        .build(),
                FilterCondition.builder()
                        .field("state")
                        .operator(Operator.EQ)
                        .value("LIVE")
                        .build()
        );
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.valueOf(50))));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "FILLED", BigDecimal.valueOf(100))));
        assertFalse(predicate.test(createOrderEvent("MSFT", "BUY", "LIVE", BigDecimal.valueOf(100))));
    }

    @Test
    void testFilterWithDateTimeField() {
        Instant now = Instant.now();
        Instant oneHourAgo = now.minusSeconds(3600);
        Instant twoHoursAgo = now.minusSeconds(7200);
        
        StreamFilter filter = StreamFilter.builder()
                .logicalOperator(StreamFilter.LogicalOperator.AND)
                .filters(List.of(
                        FilterCondition.builder()
                                .field("sendingTime")
                                .operator(Operator.GTE)
                                .value(oneHourAgo.toString())
                                .build()
                ))
                .build();
        
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(filter);
        
        // Event with sendingTime = now should match
        OrderEvent recentEvent = createOrderEventWithTime("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100), now);
        assertTrue(predicate.test(recentEvent));
        
        // Event with sendingTime = 2 hours ago should NOT match
        OrderEvent oldEvent = createOrderEventWithTime("AAPL", "BUY", "LIVE", BigDecimal.valueOf(100), twoHoursAgo);
        assertFalse(predicate.test(oldEvent));
    }

    private OrderEvent createOrderEvent(String symbol, String side, String state, BigDecimal orderQty) {
        return createOrderEventWithTime(symbol, side, state, orderQty, Instant.now());
    }

    private OrderEvent createOrderEventWithTime(String symbol, String side, String state, 
            BigDecimal orderQty, Instant sendingTime) {
        OrderDto order = OrderDto.builder()
                .orderId("ORD-001")
                .symbol(symbol)
                .side(side)
                .state(state)
                .orderQty(orderQty)
                .sendingTime(sendingTime)
                .build();
        
        return OrderEvent.builder()
                .eventType("CREATE")
                .orderId(order.getOrderId())
                .order(order)
                .build();
    }

    /** SPEC-0175 AC-7 */
    @Test
    void refusesAListWithAnUnknownValueAndNamesIt() {
        assertEquals("Filter not accepted: state IN \"NEW,WORKING\": \"WORKING\" is not one of "
                + "NEW, UNACK, LIVE, FILLED, CXL, REJ, CLOSED, EXP", refusalOfStates("NEW,WORKING"));
    }

    /** SPEC-0175 AC-7 */
    @Test
    void refusesAnEmptyList() {
        assertEquals("Filter not accepted: state IN \",\": no value", refusalOfStates(","));
        assertEquals("Filter not accepted: state IN \"\": no value", refusalOfStates(""));
    }

    /** SPEC-0175: spaces and repetitions in a list do not matter. */
    @Test
    void aListMayHaveSpacesAndRepetitions() {
        Predicate<OrderEvent> predicate = filterService.createOrderEventPredicate(states("NEW, LIVE,NEW"));

        assertTrue(predicate.test(createOrderEvent("AAPL", "BUY", "LIVE", BigDecimal.TEN)));
        assertFalse(predicate.test(createOrderEvent("AAPL", "BUY", "UNACK", BigDecimal.TEN)));
    }

    private String refusalOfStates(String list) {
        StreamFilter filter = states(list);
        return org.junit.jupiter.api.Assertions.assertThrows(FilterRefusedException.class,
                () -> filterService.createOrderEventPredicate(filter)).getMessage();
    }

    private static StreamFilter states(String list) {
        return StreamFilter.builder().filters(List.of(
                FilterCondition.builder().field("state").operator(Operator.IN).value(list).build())).build();
    }
}
