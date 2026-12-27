package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.example.common.model.Order;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.OrderSpecifications;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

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
}
