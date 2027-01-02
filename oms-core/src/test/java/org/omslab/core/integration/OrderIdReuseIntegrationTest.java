package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.omslab.common.model.State;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.core.service.command.CommandDispatch;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.jayway.jsonpath.JsonPath;

/**
 * SPEC-0204 AC-1, AC-2, AC-3 and AC-5: an order id is used once. A create that brings the id of an existing
 * order is refused for good, over Kafka and over REST, and changes nothing.
 */
class OrderIdReuseIntegrationTest extends AbstractOrderTreeIntegrationTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;

    /** AC-1, AC-3. */
    @Test
    void usedOrderIdOverKafkaIsRefusedAndThePartitionMovesOn() throws Exception {
        String orderId = createDefaultOrder("100");
        String other = createDefaultOrder("100");
        Stored before = stored(orderId);
        String clOrdId = "CL-" + UUID.randomUUID();
        String commandId = "REUSE-" + UUID.randomUUID();

        int partition = send(orderId, kafkaCreate(commandId, orderId, clOrdId)).partition();
        sendTo(partition, other, new OrderAcceptCmd(TestCommands.header(), other));

        awaitUntil(() -> !logged(commandId).isEmpty(), "the create logged");
        assertThat(logged(commandId).getFirst().get("outcome")).isEqualTo("REFUSED");
        awaitUntil(() -> state(other) == State.LIVE, "the command behind the create applied");
        assertThat(logged(commandId)).as("one attempt").singleElement()
                .satisfies(entry -> assertThat((String) entry.get("reason")).contains(reason(orderId)));
        assertThat(TestConsumers.count(commandTopic + ".oms-core.DLT", r -> orderId.equals(r.key()))).as("dead letters").isZero();
        assertUnchanged(orderId, before, clOrdId);
    }

    /** AC-2, AC-3. */
    @Test
    void usedOrderIdOverRestIs400() throws Exception {
        String orderId = createDefaultOrder("100");
        Stored before = stored(orderId);
        String clOrdId = "CL-" + UUID.randomUUID();

        MockHttpServletResponse response = postCommand("{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                + "\"orderId\":\"" + orderId + "\",\"clOrdId\":\"" + clOrdId + "\",\"sessionId\":\"" + SESSION + "\","
                + "\"account\":\"ACC-TREE\",\"symbol\":\"AAPL\",\"securityId\":\"US0378331005\","
                + "\"side\":\"BUY\",\"ordType\":\"LIMIT\",\"price\":170,\"orderQty\":100,\"timeInForce\":\"DAY\"}}");

        String body = response.getContentAsString();
        assertThat(response.getStatus()).as(body).isEqualTo(400);
        assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(body, "$.message")).contains(reason(orderId));
        assertUnchanged(orderId, before, clOrdId);
    }

    /** AC-5: the second create waits for the first one's transaction, and is refused when that commits. */
    @Test
    void concurrentCreatesWithOneOrderIdGiveOneOrder() throws Exception {
        String orderId = "ORD-" + UUID.randomUUID();
        OrderCreateCmd first = create(orderId);
        OrderCreateCmd second = create(orderId);

        CompletableFuture<CommandDispatch> answer = new TransactionTemplate(transactionManager).execute(tx -> {
            appliedOk(dispatch(first));
            Integer holder = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
            CompletableFuture<CommandDispatch> waiting = CompletableFuture.supplyAsync(() -> dispatch(second));
            try {
                awaitUntil(() -> waiting.isDone() || jdbc.queryForObject(
                        "select count(*) from pg_locks where not granted and ? = any (pg_blocking_pids(pid))",
                        Integer.class, holder) > 0, "the second create waiting for the first");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            assertThat(waiting).as("the second create waits").isNotDone();
            return waiting;
        });

        refusedWith(answer.get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS), reason(orderId));
        assertThat(jdbc.queryForList("select cl_ord_id from orders where order_id = ?", String.class, orderId))
                .containsExactly(first.getOrder().getClOrdId());
        assertThat(events(orderId)).hasSize(1);
    }

    private static String reason(String orderId) {
        return "orderId " + orderId + " is already used by another order";
    }

    private static OrderCreateCmd create(String orderId) {
        return new OrderCreateCmd().type("OrderCreateCmd").commandId(UUID.randomUUID().toString())
                .order(newOrder("100").orderId(orderId));
    }

    /** A create as another service sends it, for 100 AAPL at 170. */
    static org.omslab.common.model.msg.OrderCreateCmd kafkaCreate(String commandId, String orderId, String clOrdId) {
        return new org.omslab.common.model.msg.OrderCreateCmd(
                TestCommands.header(commandId),
                org.omslab.common.model.msg.Order.newBuilder()
                        .setOrderId(orderId)
                        .setClOrdId(clOrdId)
                        .setSessionId(SESSION)
                        .setAccount("ACC-TREE")
                        .setSymbol("AAPL")
                        .setSide(org.omslab.common.model.msg.Side.BUY)
                        .setOrdType(org.omslab.common.model.msg.OrdType.LIMIT)
                        .setPrice(new BigDecimal("170.00000000"))
                        .setOrderQty(new BigDecimal("100.00000000"))
                        .setTimeInForce(org.omslab.common.model.msg.TimeInForce.DAY)
                        .build());
    }

    private List<Map<String, Object>> logged(String commandId) {
        return jdbc.queryForList("select outcome, reason from command_log where command_id = ? order by id", commandId);
    }

    /** What the database and the orders topic hold of an order once its messages are published. */
    private record Stored(List<String> orders, List<String> events, int published) {}

    private Stored stored(String orderId) throws InterruptedException {
        awaitUntil(() -> jdbc.queryForObject("select count(*) from outbox where order_id = ?", Integer.class, orderId) == 0,
                orderId + " outbox drained");
        return new Stored(
                jdbc.queryForList("select to_jsonb(o)::text from orders o where order_id = ?", String.class, orderId),
                jdbc.queryForList("select to_jsonb(e)::text from order_events e where order_id = ? order by id", String.class, orderId),
                TestConsumers.count("orders", r -> orderId.equals(r.key())));
    }

    private void assertUnchanged(String orderId, Stored before, String clOrdId) throws InterruptedException {
        assertThat(before.orders()).hasSize(1);
        assertThat(stored(orderId)).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId)).isZero();
    }
}
