package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.OrderSpecifications;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.domain.Sort;

class OrderSpecificationsIntegrationTest extends AbstractKafkaOffIntegrationTest {

    @Autowired
    private OrderRepository orderRepository;

    @BeforeEach
    void setup() {
        orderRepository.deleteAll();

        orderRepository.save(Order.builder()
                .orderId("ORD-A")
                .symbol("AAPL")
                .price(new BigDecimal("101.50"))
                .orderQty(new BigDecimal("10"))
                .build());

        orderRepository.save(Order.builder()
                .orderId("ORD-B")
                .symbol("MSFT")
                .price(new BigDecimal("250.00"))
                .orderQty(new BigDecimal("5"))
                .build());
    }

    @Test
    void dynamic_withLikeFilter_filtersBySymbol() {
        var spec = OrderSpecifications.dynamic(Map.of("symbol__like", List.of("AAP")));
        var results = orderRepository.findAll(spec);
        assertEquals(1, results.size());
        assertEquals("ORD-A", results.get(0).getOrderId());
    }

    @Test
    void dynamic_withInvalidNumericValue_ignoresFilterGracefully() {
        var spec = OrderSpecifications.dynamic(Map.of("price__gt", List.of("not-a-number")));
        var results = orderRepository.findAll(spec);
        assertEquals(2, results.size());
    }

    /** SPEC-0173 AC-8: the storage id is a filter like any number, together with the others. */
    @Test
    void olderThanAnId() {
        for (String orderId : List.of("ORD-C", "ORD-D")) {
            orderRepository.save(Order.builder().orderId(orderId).symbol("AAPL").build());
        }
        Long newest = orderRepository.findByOrderId("ORD-D").orElseThrow().getId();
        Long older = orderRepository.findByOrderId("ORD-C").orElseThrow().getId();

        assertEquals(List.of("ORD-C", "ORD-B", "ORD-A"), newestFirst(Map.of("id__lt", List.of(newest.toString()))));
        assertEquals(List.of("ORD-A"), newestFirst(Map.of("id__lt", List.of(older.toString()), "symbol", List.of("AAPL"))));
        assertEquals(List.of("ORD-C"), newestFirst(Map.of("id", List.of(older.toString()))));
    }

    /** SPEC-0175 AC-1: exactly the orders in the listed states, together with the other filters. */
    @Test
    void aListOfStatesFindsExactlyTheirOrders() {
        ordersInEachState();

        assertEquals(List.of("LIVE", "UNACK", "NEW"), newestFirst(Map.of("state__in", List.of("NEW,UNACK,LIVE"))));
        assertEquals(3, orderRepository.count(OrderSpecifications.dynamic(Map.of("state__in", List.of("NEW,UNACK,LIVE")))));
        assertEquals(List.of("LIVE", "NEW"), newestFirst(Map.of("state__in", List.of("LIVE, NEW,NEW"))), "a space, a repetition");
        assertEquals(List.of("NEW"),
                newestFirst(Map.of("state__in", List.of("NEW,UNACK,LIVE"), "orderId__like", List.of("ew"))));
        assertEquals(List.of("LIVE"), newestFirst(Map.of("state__in", List.of("NEW,LIVE", "LIVE,FILLED"))), "both lists apply");
    }

    /** SPEC-0175 AC-7: an unknown value finds nothing, and the known ones still apply. */
    @Test
    void anUnknownValueInAListMatchesNothing() {
        ordersInEachState();

        assertEquals(List.of("NEW"), newestFirst(Map.of("state__in", List.of("NEW,WORKING"))));
        assertEquals(List.of(), newestFirst(Map.of("state__in", List.of("WORKING"))));
        assertEquals(List.of(), newestFirst(Map.of("state__in", List.of(","))));
    }

    /** SPEC-0175: a long list of unknown values is one line in the log, not one for each. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void unknownValuesInAListAreLoggedOnce(CapturedOutput output) {
        newestFirst(Map.of("state__in", List.of("NEW," + "WORKING,".repeat(50) + "OTHER")));

        assertEquals(1, output.toString().lines().filter(line -> line.contains("Unknown value")).count());
    }

    /** One order in each state, named after it; the two of the setup have none. */
    private void ordersInEachState() {
        for (State state : State.values()) {
            orderRepository.save(Order.builder().orderId(state.name()).symbol("AAPL").state(state).build());
        }
    }

    private List<String> newestFirst(Map<String, List<String>> params) {
        return orderRepository.findAll(OrderSpecifications.dynamic(params), Sort.by(Sort.Order.desc("id"))).stream()
                .map(Order::getOrderId).toList();
    }
}
