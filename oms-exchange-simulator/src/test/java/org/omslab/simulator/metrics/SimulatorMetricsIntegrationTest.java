package org.omslab.simulator.metrics;

import static org.omslab.simulator.engine.TestOrders.limit;
import static org.omslab.simulator.engine.TestOrders.market;
import static org.omslab.simulator.engine.TestOrders.order;
import static org.omslab.simulator.engine.TestOrders.update;
import static org.hamcrest.Matchers.greaterThan;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.omslab.common.model.msg.CancelState;
import org.omslab.common.model.msg.OrdType;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.common.model.msg.Side;
import org.omslab.common.model.msg.State;
import org.omslab.common.model.msg.TimeInForce;
import org.omslab.simulator.AbstractKafkaIntegrationTest;
import org.omslab.simulator.engine.ExchangeEngine;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** AC-12: the venue's activity is visible on /actuator/metrics. */
@SpringBootTest(
        properties = {
            "simulator.order-topic=orders-metrics",
            "simulator.command-topic=commands-metrics",
            "simulator.reference-prices.AAPL=170.00",
            "spring.kafka.consumer.group-id=exchange-simulator-metrics-it",
            "spring.kafka.consumer.auto-offset-reset=earliest"
        })
class SimulatorMetricsIntegrationTest extends AbstractKafkaIntegrationTest {

    @Autowired private ExchangeEngine engine;
    @Autowired private WebApplicationContext context;

    @Test
    void countersExposedOnMetricsEndpoint() throws Exception {
        String suffix = UUID.randomUUID().toString();
        OrderMessage resting = limit("M-REST-" + suffix, Side.BUY, "100", "165.00");

        engine.onOrderMessage(market("M-FILL-" + suffix, Side.BUY, "100"));
        engine.onOrderMessage(order("M-REJ-" + suffix, "ZZZZ", OrdType.MARKET, Side.BUY, "100", null, TimeInForce.DAY));
        engine.onOrderMessage(resting);
        engine.onOrderMessage(update(resting, State.LIVE, CancelState.PCXL));
        engine.onOrderMessage(update(limit("M-UNK-" + suffix, Side.BUY, "1", "165.00"), State.LIVE, CancelState.PCXL));
        engine.flush();

        for (String counter :
                List.of(
                        "simulator.orders.received",
                        "simulator.acks",
                        "simulator.executions",
                        "simulator.rejects",
                        "simulator.cancels",
                        "simulator.cancel.rejects")) {
            mockMvc().perform(get("/actuator/metrics/" + counter))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.measurements[0].value", greaterThan(0.0)));
        }
    }

    /** SPEC-0168 AC-1. */
    @Test
    void prometheusEndpointIsGone() throws Exception {
        mockMvc().perform(get("/actuator/prometheus")).andExpect(status().isNotFound());
    }

    /** SPEC-0200 AC-7: this context does not set simulator.control-api.enabled. */
    @Test
    void controlApiIsOffByDefault() throws Exception {
        mockMvc().perform(get("/api/simulator/instructions")).andExpect(status().isNotFound());
        mockMvc().perform(post("/api/simulator/instructions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"delayMs\":1}"))
                .andExpect(status().isNotFound());
    }

    private MockMvc mockMvc() {
        return MockMvcBuilders.webAppContextSetup(context).build();
    }
}
