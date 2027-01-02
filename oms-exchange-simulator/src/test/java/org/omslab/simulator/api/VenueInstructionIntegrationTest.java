package org.omslab.simulator.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.omslab.simulator.engine.TestOrders.market;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.msg.ExecutionBustCmd;
import org.omslab.common.model.msg.ExecutionCorrectCmd;
import org.omslab.common.model.msg.ExecutionCreateCmd;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.common.model.msg.OrderRejectCmd;
import org.omslab.common.model.msg.Side;
import org.omslab.simulator.AbstractKafkaIntegrationTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroSerializer;

/** SPEC-0200 AC-5, AC-6, AC-8: an instruction given over HTTP decides the answer to its order on Kafka. */
@SpringBootTest(
        properties = {
            "simulator.control-api.enabled=true",
            "simulator.order-topic=orders-instructions",
            "simulator.command-topic=commands-instructions",
            "simulator.reference-prices.AAPL=170.00",
            "spring.kafka.consumer.group-id=exchange-simulator-instructions-it",
            "spring.kafka.consumer.auto-offset-reset=earliest"
        })
class VenueInstructionIntegrationTest extends AbstractKafkaIntegrationTest {

    private static final String PATH = "/api/simulator/instructions";

    @Autowired private WebApplicationContext context;

    @Test
    void theInstructedOrderOnly() throws Exception {
        String clOrdId = UUID.randomUUID().toString();
        OrderMessage instructed = order("O1-" + clOrdId, "S1", clOrdId);
        OrderMessage otherSession = order("O2-" + clOrdId, "S2", clOrdId);
        double usedBefore = used();

        instruct(clOrdId).andExpect(status().isNoContent());
        mvc().perform(get(PATH)).andExpect(status().isOk()).andExpect(jsonPath("$[0].clOrdId").value(clOrdId));

        Map<String, List<Object>> commands = commandsFor(List.of(otherSession, instructed, instructed), 3);

        List<Object> others = commands.get(otherSession.getOrderId());
        assertEquals(2, others.size());
        assertInstanceOf(OrderAcceptCmd.class, others.get(0));
        assertInstanceOf(ExecutionCreateCmd.class, others.get(1));
        List<Object> rejects = commands.get(instructed.getOrderId());
        assertEquals(1, rejects.size(), "the redelivered order is not answered again");
        assertEquals("no capacity", assertInstanceOf(OrderRejectCmd.class, rejects.getFirst()).getText());

        assertEquals(usedBefore + 1, used());
        mvc().perform(get(PATH)).andExpect(content().json("[]"));
        instruct(clOrdId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("urn:oms:error:order-already-received"));
    }

    /** SPEC-0202 AC-5: the bust and the correction as oms-core reads them. */
    @Test
    void aBustAndACorrectionNameTheFill() throws Exception {
        String clOrdId = UUID.randomUUID().toString();
        OrderMessage busted = order("B-" + clOrdId, "S1", "B-" + clOrdId);
        OrderMessage corrected = order("C-" + clOrdId, "S1", "C-" + clOrdId);
        send("{\"sessionId\":\"S1\",\"clOrdId\":\"B-" + clOrdId + "\",\"fault\":\"BUST_FILL\"}").andExpect(status().isNoContent());
        send("{\"sessionId\":\"S1\",\"clOrdId\":\"C-" + clOrdId + "\",\"fault\":\"CORRECT_FILL\",\"correctedQty\":40}").andExpect(status().isNoContent());

        Map<String, List<Object>> commands = commandsFor(List.of(busted, corrected), 6);

        List<Object> bustedOrder = commands.get(busted.getOrderId());
        String bustedFill = assertInstanceOf(ExecutionCreateCmd.class, bustedOrder.get(1)).getExecution().getExecId();
        ExecutionBustCmd bust = assertInstanceOf(ExecutionBustCmd.class, bustedOrder.get(2));
        assertEquals(busted.getOrderId(), bust.getOrderId());
        assertEquals(bustedFill, bust.getExecutionId());
        assertEquals("BUST-" + bustedFill, bust.getHeader().getCommandId());

        List<Object> correctedOrder = commands.get(corrected.getOrderId());
        String correctedFill = assertInstanceOf(ExecutionCreateCmd.class, correctedOrder.get(1)).getExecution().getExecId();
        ExecutionCorrectCmd correction = assertInstanceOf(ExecutionCorrectCmd.class, correctedOrder.get(2));
        assertEquals(corrected.getOrderId(), correction.getOrderId());
        assertEquals(correctedFill, correction.getExecRefId());
        assertEquals(0, new BigDecimal("40").compareTo(correction.getLastQty()));
        assertEquals("CORRECT-" + correction.getExecId(), correction.getHeader().getCommandId());

        mvc().perform(get("/actuator/metrics/simulator.faults").param("tag", "fault:BUST_FILL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.measurements[0].value").value(1.0));
    }

    /** The limits hold in the running application too, where Spring wraps the controller. */
    @Test
    void refusesAnInvalidInstruction() throws Exception {
        send("{\"sessionId\":\"S1\",\"clOrdId\":\"C1\",\"delayMs\":60001}")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.errors.delayMs").exists());
    }

    // ----------------------------------------------------------------------------------------

    private static OrderMessage order(String orderId, String sessionId, String clOrdId) {
        OrderMessage order = market(orderId, Side.BUY, "100");
        order.setSessionId(sessionId);
        order.setClOrdId(clOrdId);
        return order;
    }

    private ResultActions instruct(String clOrdId) throws Exception {
        return send("{\"sessionId\":\"S1\",\"clOrdId\":\"" + clOrdId + "\",\"rejectReason\":\"no capacity\"}");
    }

    private ResultActions send(String body) throws Exception {
        return mvc().perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private double used() throws Exception {
        String metric = mvc().perform(get("/actuator/metrics/simulator.instructions.used"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonPath.<Number>read(metric, "$.measurements[0].value").doubleValue();
    }

    private MockMvc mvc() {
        return MockMvcBuilders.webAppContextSetup(context).build();
    }

    /** Publishes the messages and collects the commands by order, until the expected number and 1 s of silence. */
    private Map<String, List<Object>> commandsFor(List<OrderMessage> messages, int expected) throws Exception {
        Map<String, List<Object>> found = new HashMap<>();
        var producers = new DefaultKafkaProducerFactory<String, Object>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, KafkaAvroSerializer.class,
                "schema.registry.url", REGISTRY));
        var consumers = new DefaultKafkaConsumerFactory<String, Object>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class,
                "schema.registry.url", REGISTRY,
                "specific.avro.reader", true));
        try (Consumer<String, Object> commands = consumers.createConsumer()) {
            commands.subscribe(List.of("commands-instructions"));
            KafkaTemplate<String, Object> orders = new KafkaTemplate<>(producers);
            for (OrderMessage message : messages) {
                orders.send("orders-instructions", message.getOrderId(), message).get(10, TimeUnit.SECONDS);
            }
            int count = 0;
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (System.nanoTime() < deadline) {
                var records = commands.poll(Duration.ofSeconds(1));
                records.forEach(r -> found.computeIfAbsent(r.key(), k -> new ArrayList<>()).add(r.value()));
                count += records.count();
                if (records.isEmpty() && count >= expected) {
                    break;
                }
            }
        } finally {
            producers.destroy();
        }
        return found;
    }
}
