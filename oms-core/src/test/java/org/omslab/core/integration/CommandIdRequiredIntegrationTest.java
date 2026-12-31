package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.omslab.common.model.Order;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderRepository;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.testsupport.WithEveryOmsRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0145: over REST every command but a create carries a commandId, a repeat is answered as one
 * whichever id gives it away, and every new event can be found by a correlation id. Kafka is off
 * here, so no relay publishes and deletes the outbox rows the tests read.
 */
@WithEveryOmsRole
class CommandIdRequiredIntegrationTest extends AbstractKafkaOffIntegrationTest {

    private static final String DUPLICATE = "urn:oms:error:duplicate-command";

    @Autowired private WebApplicationContext webApplicationContext;
    @Autowired private OrderRepository orderRepository;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private OutboxRepository outboxRepository;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .addFilters(AbstractKafkaPostgresIntegrationTest.everyRoleOnAnyThread()).build();
    }

    /** AC-1: the refusal names the field and leaves the order, its events and the outbox alone. */
    @Test
    void aRefusedCancelRequestChangesNothing() throws Exception {
        String orderId = liveOrder();
        Order before = order(orderId);
        int events = events(orderId).size();
        int staged = outbox(orderId).size();

        MockHttpServletResponse refused = execute("{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}");

        assertThat(refused.getStatus()).isEqualTo(400);
        assertThat(this.<List<String>>read(refused, "$.errors.commandId")).containsExactly("must not be blank");
        assertThat(order(orderId).getVersion()).isEqualTo(before.getVersion());
        assertThat(order(orderId).getCancelState()).isEqualTo(before.getCancelState());
        assertThat(events(orderId)).hasSize(events);
        assertThat(outbox(orderId)).hasSize(staged);
    }

    /** AC-2: a create sent again is still recognised by its session and client order id. */
    @Test
    void aResentCreateAnswersAsBefore() throws Exception {
        String create = create("CL-" + UUID.randomUUID());
        MockHttpServletResponse first = execute(create);
        assertThat(first.getStatus()).as(first.getContentAsString()).isEqualTo(201);
        String orderId = read(first, "$.id");

        MockHttpServletResponse again = execute(create);

        assertThat(again.getStatus()).isEqualTo(400);
        assertThat(this.<String>read(again, "$.message")).contains("Duplicate order for sessionId=SES-0145");
        assertThat(events(orderId)).hasSize(1);
    }

    /** AC-3: the state allows the cancel request again, so only its commandId gives the repeat away. */
    @Test
    void aCancelRequestRepeatedAfterACancelRejectIsADuplicate() throws Exception {
        String orderId = liveOrder();
        String cancelRequest = command("OrderCancelRequestCmd", orderId, "CR-" + UUID.randomUUID());
        assertThat(execute(cancelRequest).getStatus()).isEqualTo(200);
        assertThat(execute(command("OrderCancelRejectCmd", orderId, "CJ-" + UUID.randomUUID())).getStatus()).isEqualTo(200);
        int events = events(orderId).size();

        MockHttpServletResponse repeated = execute(cancelRequest);

        assertThat(repeated.getStatus()).isEqualTo(409);
        assertThat(this.<String>read(repeated, "$.type")).isEqualTo(DUPLICATE);
        assertThat(events(orderId)).hasSize(events);
        // Another request, with an id of its own, is a new one.
        assertThat(execute(command("OrderCancelRequestCmd", orderId, "CR-" + UUID.randomUUID())).getStatus()).isEqualTo(200);
    }

    /** AC-4: two deliveries of one command at once: one is applied, the other is told so. */
    @Test
    void twoIdenticalCommandsAtOnceApplyOnce() throws Exception {
        String orderId = liveOrder();
        String commandId = "CR-" + UUID.randomUUID();
        String cancelRequest = command("OrderCancelRequestCmd", orderId, commandId);

        List<Integer> answers = new ArrayList<>();
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> sent = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                sent.add(pool.submit(() -> {
                    together.await(30, TimeUnit.SECONDS);
                    return execute(cancelRequest).getStatus();
                }));
            }
            for (Future<Integer> answer : sent) {
                answers.add(answer.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(answers).containsExactlyInAnyOrder(200, 409);
        assertThat(events(orderId)).filteredOn(event -> commandId.equals(event.getCommandId())).hasSize(1);
    }

    /** AC-5: a fill the order has, reported under a new commandId, is a repeat and not a bad request. */
    @Test
    void aRepeatedFillAnswers409() throws Exception {
        String orderId = liveOrder();
        String execId = orderId + "-E1";
        assertThat(execute(fill(orderId, execId, "")).getStatus()).isEqualTo(201);
        Order before = order(orderId);
        int events = events(orderId).size();
        String commandId = "F-" + UUID.randomUUID();

        MockHttpServletResponse repeated = execute(fill(orderId, execId, "", commandId));

        assertThat(repeated.getStatus()).isEqualTo(409);
        assertThat(this.<String>read(repeated, "$.type")).isEqualTo(DUPLICATE);
        assertThat(this.<String>read(repeated, "$.detail")).contains(execId);
        assertThat(this.<String>read(repeated, "$.orderId")).isEqualTo(orderId);
        assertThat(this.<String>read(repeated, "$.commandId")).isEqualTo(commandId);
        Order after = order(orderId);
        assertThat(after.getCumQty()).isEqualByComparingTo(before.getCumQty());
        assertThat(after.getLeavesQty()).isEqualByComparingTo(before.getLeavesQty());
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
        assertThat(events(orderId)).hasSize(events);
        assertThat(executionRepository.findAll()).filteredOn(execution -> orderId.equals(execution.getOrderId())).hasSize(1);
    }

    /** AC-6: without a correlation id, events and outbox rows carry the root order's id. */
    @Test
    void aCommandWithoutCorrelationIdGetsTheRootOrderId() throws Exception {
        String orderId = liveOrder();
        assertThat(execute(fill(orderId, orderId + "-E1", "\"correlationId\":\" \",")).getStatus()).isEqualTo(201);
        String root = order(orderId).getRootOrderId() != null ? order(orderId).getRootOrderId() : orderId;

        // The create, the accept and the fill, whose blank correlation id counts as none.
        assertThat(events(orderId)).hasSize(3).extracting(OrderEvent::getCorrelationId).containsOnly(root);
        assertThat(outbox(orderId)).extracting(OutboxMessage::getAggregateType)
                .contains(OutboxMessage.AggregateType.ORDER, OutboxMessage.AggregateType.EXECUTION);
        assertThat(pointers(orderId)).extracting(OutboxMessage::getCorrelationId).containsOnly(root);
    }

    /** AC-7: the caller's correlation id is stored as sent. */
    @Test
    void aSentCorrelationIdIsKept() throws Exception {
        String orderId = liveOrder();
        String correlationId = "flow-" + UUID.randomUUID();
        assertThat(execute(fill(orderId, orderId + "-E1", "\"correlationId\":\"" + correlationId + "\",")).getStatus()).isEqualTo(201);

        long version = events(orderId).getLast().getVersion();
        assertThat(events(orderId).getLast().getCorrelationId()).isEqualTo(correlationId);
        assertThat(pointers(orderId)).filteredOn(row -> row.getOrderVersion() == version)
                .hasSize(2).extracting(OutboxMessage::getCorrelationId).containsOnly(correlationId);
    }

    /** AC-10: the body mission control's load generator sends: a type, a version and an order. */
    @Test
    void aCreateAsTheClientsSendItIsApplied() throws Exception {
        MockHttpServletResponse created = execute(create("CL-" + UUID.randomUUID()));

        assertThat(created.getStatus()).as(created.getContentAsString()).isEqualTo(201);
        assertThat(events(read(created, "$.id"))).singleElement()
                .extracting(OrderEvent::getCorrelationId).asString().isNotBlank();
    }

    // --- helpers -------------------------------------------------------------------------------

    private String liveOrder() throws Exception {
        String orderId = read(execute(create("CL-" + UUID.randomUUID())), "$.id");
        assertThat(execute(command("OrderAcceptCmd", orderId, "A-" + UUID.randomUUID())).getStatus()).isEqualTo(200);
        return orderId;
    }

    private static String create(String clOrdId) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{\"sessionId\":\"SES-0145\",\"clOrdId\":\"" + clOrdId
                + "\",\"account\":\"ACC-DUP\",\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"orderQty\":100,"
                + "\"price\":170,\"timeInForce\":\"DAY\"}}";
    }

    private static String command(String type, String orderId, String commandId) {
        return "{\"type\":\"" + type + "\",\"apiVersion\":\"1.0.0\",\"commandId\":\"" + commandId + "\",\"orderId\":\"" + orderId + "\"}";
    }

    private static String fill(String orderId, String execId, String correlation) {
        return fill(orderId, execId, correlation, "F-" + UUID.randomUUID());
    }

    private static String fill(String orderId, String execId, String correlation, String commandId) {
        return "{\"type\":\"ExecutionCreateCmd\",\"apiVersion\":\"1.0.0\"," + correlation + "\"commandId\":\"" + commandId
                + "\",\"execution\":{\"symbol\":\"AAPL\",\"execId\":\"" + execId + "\",\"orderId\":\"" + orderId
                + "\",\"lastQty\":40,\"lastPx\":170,\"execType\":\"F\"}}";
    }

    private MockHttpServletResponse execute(String body) throws Exception {
        return mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    private <T> T read(MockHttpServletResponse response, String path) throws Exception {
        return JsonPath.read(response.getContentAsString(), path);
    }

    private Order order(String orderId) {
        return orderRepository.findByOrderId(orderId).orElseThrow();
    }

    private List<OrderEvent> events(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId);
    }

    private List<OutboxMessage> outbox(String orderId) {
        return outboxRepository.findAll().stream().filter(row -> orderId.equals(row.getOrderId())).toList();
    }

    /** The rows the event appender stages; a PROJECTION row names no command. */
    private List<OutboxMessage> pointers(String orderId) {
        return outbox(orderId).stream().filter(row -> row.getAggregateType() != OutboxMessage.AggregateType.PROJECTION).toList();
    }
}
