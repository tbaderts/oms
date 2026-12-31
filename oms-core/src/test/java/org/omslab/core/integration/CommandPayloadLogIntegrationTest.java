package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.core.support.CommandPathLog;
import org.omslab.core.support.CommandPathLog.Line;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import ch.qos.logback.classic.Level;
import tools.jackson.databind.json.JsonMapper;

/** SPEC-0141: the payload logger writes each command as JSON that the command API accepts again. */
class CommandPayloadLogIntegrationTest extends AbstractCommandLogLinesIntegrationTest {

    @Autowired JsonMapper jsonMapper;

    /** AC-9. The create names its order, so that the acceptance logged after it still fits when both are replayed. */
    @Test
    void thePayloadLineReplaysAsTheSameCommand() throws Exception {
        log.level(CommandPathLog.PAYLOAD, Level.DEBUG);
        String orderId = "ORD-REPLAY-" + UUID.randomUUID();
        String clOrdId = "CL-" + UUID.randomUUID();
        assertThat(postCommand(createJson(orderId, clOrdId)).getStatus()).isEqualTo(201);
        send(orderId, new OrderAcceptCmd(TestCommands.header(), orderId));
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");
        Order first = order(orderId);
        awaitPublished(orderId);

        List<String> payloads = payloads(orderId);
        assertThat(payloads).as("one line per command").hasSize(2);
        assertThat(jsonMapper.readTree(payloads.get(0)).get("type").asString()).isEqualTo("OrderCreateCmd");
        assertThat(jsonMapper.readTree(payloads.get(1)).get("type").asString()).isEqualTo("OrderAcceptCmd");

        for (String table : List.of("outbox", "order_events", "command_log", "orders")) {
            jdbc.update("delete from " + table);
        }
        assertThat(orderRepository.findByOrderId(orderId)).isEmpty();
        for (String payload : payloads) {
            var answer = postCommand(payload);
            assertThat(answer.getStatus()).as(payload + "\n" + answer.getContentAsString()).isBetween(200, 299);
        }

        assertThat(order(orderId)).usingRecursiveComparison()
                .withComparatorForType(java.math.BigDecimal::compareTo, java.math.BigDecimal.class)
                .comparingOnlyFields("orderId", "sessionId", "clOrdId", "account", "symbol", "side", "ordType", "orderQty", "price",
                        "timeInForce", "state", "cumQty", "leavesQty", "version")
                .isEqualTo(first);
    }

    /** AC-10. */
    @Test
    void noPayloadAtTheDefaultLevel() throws Exception {
        String clOrdId = "CL-" + UUID.randomUUID();
        var answer = postCommand(createJson(null, clOrdId));
        assertThat(answer.getStatus()).isEqualTo(201);
        String orderId = com.jayway.jsonpath.JsonPath.read(answer.getContentAsString(), "$.id");
        send(orderId, new OrderAcceptCmd(TestCommands.header(), orderId));
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");

        assertThat(log.lines()).as("the two outcome lines").isNotEmpty();
        assertThat(log.lines().stream().filter(line -> line.logger().equals(CommandPathLog.PAYLOAD))).isEmpty();
        assertThat(log.lines().stream().filter(line -> line.message().contains(clOrdId)))
                .as("no outcome line names the clOrdId, so any line that does printed the payload").isEmpty();
    }

    private List<String> payloads(String orderId) {
        return log.lines().stream().filter(line -> line.logger().equals(CommandPathLog.PAYLOAD) && line.isAbout(orderId)).map(Line::message).toList();
    }

    private static String createJson(String orderId, String clOrdId) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                + (orderId != null ? "\"orderId\":\"" + orderId + "\"," : "")
                + "\"sessionId\":\"SES-LOG\",\"clOrdId\":\"" + clOrdId + "\",\"account\":\"ACC-TREE\",\"symbol\":\"AAPL\","
                + "\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,\"price\":172.06,\"timeInForce\":\"DAY\"}}";
    }
}
