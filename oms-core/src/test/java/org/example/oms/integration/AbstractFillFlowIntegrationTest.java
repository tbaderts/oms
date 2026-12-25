package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.common.model.msg.Execution;
import org.example.common.model.msg.ExecutionCreateCmd;
import org.example.common.model.msg.OrderAcceptCmd;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Order and fill helpers for the projection tests (SPEC-0020): create a live order, apply fills over
 * REST or Kafka, wait for them.
 */
abstract class AbstractFillFlowIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    /** The deadline of this class's waits: {@link TestWindows#PATIENT} (SPEC-0113). */
    static final Duration TIMEOUT = TestWindows.PATIENT;

    @Autowired OrderCreateCommandProcessor orderCreateCommandProcessor;
    @Autowired OrderRepository orderRepository;
    @Autowired ExecutionRepository executionRepository;
    @Autowired ProducerFactory<Object, Object> producerFactory;
    @Autowired WebApplicationContext webApplicationContext;
    @org.springframework.beans.factory.annotation.Value("${kafka.command-topic}") String commandTopic;

    private KafkaTemplate<String, Object> commands;

    @BeforeEach
    void setUpCommands() {
        commands = TestCommands.commandTemplate(producerFactory);
    }

    String createLiveOrder() throws Exception {
        return createLiveOrder(null, "ACC-PRJ");
    }

    /** Creates a limit order for 100 (optionally under a root) and waits until it is LIVE. */
    String createLiveOrder(String rootOrderId, String account) throws Exception {
        return createLiveOrder(rootOrderId, account, "CL-" + UUID.randomUUID());
    }

    /** As {@link #createLiveOrder(String, String)}, with the given clOrdId (session {@code SES-PRJ}). */
    String createLiveOrder(String rootOrderId, String account, String clOrdId) throws Exception {
        String orderId = createOrder(rootOrderId, account, clOrdId);
        send(orderId, new OrderAcceptCmd(TestCommands.header(), orderId));
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");
        return orderId;
    }

    /** Creates a limit order for 100 and leaves it UNACK: the venue has not accepted it yet. */
    String createOrder(String rootOrderId, String account, String clOrdId) {
        var order = new org.example.common.model.cmd.Order()
                .clOrdId(clOrdId)
                .sessionId("SES-PRJ")
                .account(account)
                .symbol("AAPL")
                .side(Side.BUY)
                .ordType(OrdType.LIMIT)
                .price(new BigDecimal("170"))
                .orderQty(new BigDecimal("100"))
                .timeInForce(TimeInForce.DAY)
                .rootOrderId(rootOrderId)
                .parentOrderId(rootOrderId);
        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), Instant.now());
        assertTrue(result.isSuccess(), result.getErrorMessage());
        return result.getOrderId();
    }

    /** Posts a fill at 170 over REST and returns the HTTP status. */
    int postFill(String execId, String orderId, String lastQty, String transactTime) throws Exception {
        return postFill(execId, orderId, lastQty, transactTime, "170");
    }

    /** Posts a fill over REST and returns the HTTP status. */
    int postFill(String execId, String orderId, String lastQty, String transactTime, String lastPx) throws Exception {
        return postFill(execId, orderId, lastQty, transactTime, lastPx, "\"symbol\":\"AAPL\",");
    }

    /** Posts a fill over REST with the given instrument JSON (each field followed by a comma). */
    int postFill(String execId, String orderId, String lastQty, String transactTime, String lastPx, String instrumentJson)
            throws Exception {
        return mockMvc()
                .perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"version\":\"1.0.0\",\"execution\":{"
                                + instrumentJson
                                + "\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId + "\","
                                + "\"lastQty\":" + lastQty + ",\"lastPx\":" + lastPx + ","
                                + "\"execType\":\"F\",\"lastMkt\":\"XSIM\""
                                + (transactTime != null ? ",\"transactTime\":\"" + transactTime + "\"" : "")
                                + "}}"))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    static ExecutionCreateCmd fill(String execId, String orderId, String lastQty) {
        var execution = Execution.newBuilder().setSymbol("AAPL")
                .setExecId(execId)
                .setOrderId(orderId)
                .setLastQty(new BigDecimal(lastQty).setScale(4, RoundingMode.HALF_UP))
                .setLastPx(new BigDecimal("170").setScale(4, RoundingMode.HALF_UP))
                .setExecType("F")
                .setLastMkt("XSIM")
                .setTransactTime(Instant.now())
                .build();
        return new ExecutionCreateCmd(TestCommands.header(), execution);
    }

    /** Sends a command and returns where it landed. */
    org.apache.kafka.clients.producer.RecordMetadata send(String key, Object command) throws Exception {
        return commands.send(commandTopic, key, command).get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
    }

    /** Sends a command to a given partition, whatever its key: to put another order's command behind a record. */
    org.apache.kafka.clients.producer.RecordMetadata sendTo(int partition, String key, Object command) throws Exception {
        return commands.send(commandTopic, partition, key, command).get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
    }

    long executionCount(String orderId) {
        return executionRepository.findAll().stream().filter(e -> orderId.equals(e.getOrderId())).count();
    }

    State state(String orderId) {
        return orderRepository.findByOrderId(orderId).map(Order::getState).orElse(null);
    }

    MockMvc mockMvc() {
        // postFill may run on worker threads (concurrency tests): they send as every role too (SPEC-0098).
        return MockMvcBuilders.webAppContextSetup(webApplicationContext).addFilters(everyRoleOnAnyThread()).build();
    }

    static void awaitUntil(BooleanSupplier condition, String description) throws InterruptedException {
        Await.until(description, TIMEOUT, condition);
    }
}
