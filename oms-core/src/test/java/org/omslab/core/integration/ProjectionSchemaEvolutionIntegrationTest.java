package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import org.apache.avro.Schema;
import org.apache.kafka.clients.consumer.Consumer;
import org.omslab.common.model.msg.OrdType;
import org.omslab.common.model.msg.OrderExecution;
import org.omslab.common.model.msg.Side;
import org.omslab.common.model.msg.State;
import org.omslab.core.mapper.AvroPayloadCodecTest;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.OutboxRelay;
import org.omslab.core.service.WriterSchemaIds;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;

import io.confluent.kafka.schemaregistry.avro.AvroSchema;
import io.confluent.kafka.schemaregistry.testutil.MockSchemaRegistry;

/**
 * SPEC-0049 AC-8: a PROJECTION row records the registry id of the schema its payload was encoded
 * with, and the relay decodes it with that writer schema and the current class as reader. A row
 * staged with an older schema of the record (as if a deployment had changed it in between) is
 * published with its values and the new field's default, and is not failed.
 *
 * <p>Runs in the default world (SPEC-0113). Classes run one at a time and Spring pauses the other
 * cached contexts, which releases their leadership, so this context leads the relay; a
 * {@code @BeforeEach} makes that precondition explicit.
 */
class ProjectionSchemaEvolutionIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final String ORDER_EXECUTIONS = "oms_order_executions";

    @Autowired WriterSchemaIds writerSchemaIds;
    @Autowired OutboxRepository outboxRepository;
    @Autowired OutboxRelay relay;
    @Autowired ConsumerFactory<Object, Object> consumerFactory;
    @Autowired Leadership leadership;

    /** The rows staged here are published by this context's relay, so it must lead the relay of its world. */
    @BeforeEach
    void leadsTheRelay() throws InterruptedException {
        Await.until("this context leads the outbox relay", TestWindows.PATIENT, () -> leadership.holds(Role.OUTBOX_RELAY));
    }

    /** A fill's PROJECTION row records the id of the schema its payload was encoded with. */
    @Test
    void aStagedProjectionRowRecordsItsWriterSchemaId() throws Exception {
        Schema current = OrderExecution.getClassSchema();
        writerSchemaIds.idFor(ORDER_EXECUTIONS, current);
        awaitUntil(() -> writerSchemaIds.idFor(ORDER_EXECUTIONS, current) != null, "the schema id is known");
        Integer id = writerSchemaIds.idFor(ORDER_EXECUTIONS, current);

        String orderId = createLiveOrder();
        relay.stop();
        try {
            assertEquals(201, postFill(orderId + "-E1", orderId, "10", null));
            OutboxMessage projection = outboxRepository.findAll().stream()
                    .filter(row -> row.getAggregateType() == OutboxMessage.AggregateType.PROJECTION)
                    .filter(row -> orderId.equals(row.getOrderId()))
                    .findFirst()
                    .orElseThrow();
            assertEquals(id, projection.getPayloadSchemaId(), "the row carries the writer schema's registry id");
        } finally {
            relay.start();
        }
    }

    /** AC-8: a row encoded with an older registered schema still publishes, with the new field's default. */
    @Test
    void aRowStagedWithAnOlderSchemaStillPublishes() throws Exception {
        Schema older = AvroPayloadCodecTest.withoutField(OrderExecution.getClassSchema(), "tradeDate");
        int olderId = MockSchemaRegistry.getClientForScope("oms-it")
                .register(ORDER_EXECUTIONS + "-value", new AvroSchema(older));
        String orderId = "ORD-OLD-" + UUID.randomUUID();
        OrderExecution staged = OrderExecution.newBuilder()
                .setExecId(orderId + "-E1").setLastQty(new BigDecimal("40.0000")).setLastPx(new BigDecimal("170.0000"))
                .setExecType("F").setLastCapacity(null).setLastMkt("XNAS").setTransactTime(Instant.parse("2026-11-08T10:00:00Z"))
                .setOrderId(orderId).setRootOrderId(orderId).setParentOrderId(null).setLeg(null).setClOrdId("CL-OLD")
                .setSessionId("S-OLD").setAccount("ACC-OLD").setSide(Side.BUY).setSymbol("AAPL").setSecurityId(null)
                .setOrdType(OrdType.LIMIT).setPrice(new BigDecimal("170.0000")).setOrderQty(new BigDecimal("100.0000"))
                .setSettlCurrency("USD").setExDestination("XNAS").setCumQty(new BigDecimal("40.0000"))
                .setLeavesQty(new BigDecimal("60.0000")).setAvgPx(new BigDecimal("170.0000")).setState(State.LIVE)
                .setEventId(903L).setOrderVersion(3L).setTradeDate(LocalDate.of(2026, 11, 8))
                .build();

        try (Consumer<Object, Object> consumer = TestConsumers.atEnd(consumerFactory, ORDER_EXECUTIONS)) {
            OutboxMessage row = outboxRepository.save(OutboxMessage.builder()
                    .aggregateType(OutboxMessage.AggregateType.PROJECTION)
                    .messageKey(orderId)
                    .orderId(orderId)
                    .topic(ORDER_EXECUTIONS)
                    .eventId(903)
                    .orderVersion(3)
                    .payloadType(OrderExecution.getClassSchema().getFullName())
                    .payload(AvroPayloadCodecTest.encodeWith(older, staged))
                    .payloadSchemaId(olderId)
                    .createdAt(Instant.now())
                    .attempts(0)
                    .build());

            OrderExecution published = (OrderExecution) TestConsumers.first(consumer,
                    value -> value instanceof OrderExecution fill && orderId.equals(fill.getOrderId()),
                    "the staged row of " + orderId + " on " + ORDER_EXECUTIONS);
            assertEquals(orderId + "-E1", published.getExecId());
            assertEquals(0, new BigDecimal("40").compareTo(published.getCumQty()));
            assertEquals(State.LIVE, published.getState());
            assertEquals(903L, published.getEventId());
            assertEquals(3L, published.getOrderVersion());
            assertNull(published.getTradeDate(), "the field the older schema lacks takes its default");
            awaitUntil(() -> outboxRepository.findById(row.getId()).isEmpty(), "the row was published, not failed");
        }
    }

}
