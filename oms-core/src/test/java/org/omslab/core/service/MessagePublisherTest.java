package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.omslab.common.model.Execution;
import org.omslab.common.model.Order;
import org.omslab.common.model.msg.OrderExecution;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.core.mapper.AvroPayloadCodec;
import org.omslab.core.mapper.ExecutionMessageMapper;
import org.omslab.core.mapper.OrderExecutionMessageMapper;
import org.omslab.core.mapper.OrderMessageMapper;
import org.omslab.core.model.OutboxMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

@ExtendWith(MockitoExtension.class)
class MessagePublisherTest {

    @Mock private KafkaTemplate<String, Object> kafkaTemplate;
    @Mock private OrderMessageMapper orderMessageMapper;
    @Mock private ExecutionMessageMapper executionMessageMapper;
    @Mock private OrderExecutionMessageMapper orderExecutionMessageMapper;
    private final AvroPayloadCodec payloadCodec = new AvroPayloadCodec();

    private MessagePublisher messagePublisher;

    @BeforeEach
    void setUp() {
        messagePublisher =
                new MessagePublisher(
                        kafkaTemplate,
                        null,
                        orderMessageMapper,
                        executionMessageMapper,
                        orderExecutionMessageMapper,
                        payloadCodec);
    }

    // SPEC-0020: a message with its own payload is decoded from the generic payload and sent with the row's key.
    @Test
    void publish_sendsProjectionPayload() throws Exception {
        OrderExecution record = OrderExecution.newBuilder()
                .setExecId("EX-9")
                .setOrderId("ORD-9")
                .setRootOrderId("ROOT-9")
                .setLastQty(new java.math.BigDecimal("6.5536"))
                .setEventId(904L)
                .setOrderVersion(4L)
                .setTradeDate(java.time.LocalDate.of(2026, 10, 31))
                .build();
        OutboxMessage message =
                OutboxMessage.builder()
                        .id(5L)
                        .aggregateType(OutboxMessage.AggregateType.PROJECTION)
                        .messageKey("ROOT-9")
                        .eventId(904L)
                        .orderVersion(4L)
                        .topic("oms_order_executions")
                        .payloadType(OrderExecution.getClassSchema().getFullName())
                        .payload(payloadCodec.encode(record))
                        .createdAt(Instant.now())
                        .build();
        when(kafkaTemplate.send(eq("oms_order_executions"), eq("ROOT-9"), any()))
                .thenReturn(
                        CompletableFuture.completedFuture(
                                sendResult("oms_order_executions", "ROOT-9")));

        messagePublisher.publishAsync(message).join();

        verify(kafkaTemplate).send("oms_order_executions", "ROOT-9", record);
    }

    // SPEC-0019 rows staged before SPEC-0020: the fill with its order, from the two payload columns.
    @Test
    void publish_stillSendsLegacyOrderExecutionRows() throws Exception {
        Instant stagedAt = Instant.parse("2026-10-31T09:00:00Z");
        Order order = Order.builder().orderId("ORD-1").rootOrderId("ROOT-1").build();
        Execution execution = Execution.builder().execId("EX-1").orderId("ORD-1").build();
        OutboxMessage message =
                OutboxMessage.builder()
                        .id(3L)
                        .aggregateType(OutboxMessage.AggregateType.ORDER_EXECUTION)
                        .messageKey("ROOT-1")
                        .eventId(909L)
                        .orderVersion(9L)
                        .topic("oms_order_executions")
                        .orderPayload(order)
                        .executionPayload(execution)
                        .createdAt(stagedAt)
                        .build();

        OrderExecution avro = org.mockito.Mockito.mock(OrderExecution.class);
        when(orderExecutionMessageMapper.toOrderExecutionMessage(execution, order, new AppendedEvent(909L, 9L), stagedAt))
                .thenReturn(avro);
        when(kafkaTemplate.send(eq("oms_order_executions"), eq("ROOT-1"), any()))
                .thenReturn(
                        CompletableFuture.completedFuture(
                                sendResult("oms_order_executions", "ROOT-1")));

        messagePublisher.publishAsync(message).join();

        verify(kafkaTemplate).send("oms_order_executions", "ROOT-1", avro);
    }

    @Test
    void publish_refusesOrderExecutionWithoutPayload() {
        OutboxMessage message =
                OutboxMessage.builder()
                        .id(4L)
                        .aggregateType(OutboxMessage.AggregateType.ORDER_EXECUTION)
                        .messageKey("ROOT-1")
                        .topic("oms_order_executions")
                        .createdAt(Instant.now())
                        .build();

        assertThrows(IllegalStateException.class, () -> messagePublisher.publishAsync(message));
    }

    @Test
    void publish_sendsOrderPayloadKeyedByOrderId() throws Exception {
        Order order = Order.builder().orderId("ORD-1").build();
        OutboxMessage message = orderOutbox(order);

        OrderMessage avro = org.mockito.Mockito.mock(OrderMessage.class);
        when(orderMessageMapper.toOrderMessage(order, new AppendedEvent(907L, 7L))).thenReturn(avro);
        when(kafkaTemplate.send(eq("oms_orders"), eq("ORD-1"), any()))
                .thenReturn(CompletableFuture.completedFuture(sendResult("oms_orders", "ORD-1")));

        messagePublisher.publishAsync(message).join();

        verify(kafkaTemplate).send("oms_orders", "ORD-1", avro);
    }

    @Test
    void publish_sendsExecutionPayloadToExecutionTopic() throws Exception {
        Execution execution = Execution.builder().execId("EX-1").orderId("ORD-1").build();
        OutboxMessage message =
                OutboxMessage.builder()
                        .id(2L)
                        .aggregateType(OutboxMessage.AggregateType.EXECUTION)
                        .messageKey("EX-1")
                        .eventId(905L)
                        .orderVersion(5L)
                        .topic("oms_executions")
                        .executionPayload(execution)
                        .createdAt(Instant.now())
                        .build();

        org.omslab.common.model.msg.Execution avro =
                org.omslab.common.model.msg.Execution.newBuilder()
                        .setExecId("EX-1")
                        .setOrderId("ORD-1")
                        .build();
        when(executionMessageMapper.toExecutionMessage(execution, null, new AppendedEvent(905L, 5L))).thenReturn(avro);
        when(kafkaTemplate.send(eq("oms_executions"), eq("EX-1"), any()))
                .thenReturn(
                        CompletableFuture.completedFuture(sendResult("oms_executions", "EX-1")));

        messagePublisher.publishAsync(message).join();

        verify(kafkaTemplate).send("oms_executions", "EX-1", avro);
    }

    /**
     * The relay decides what a send failure means, so the publisher must not swallow it. Swallowing
     * here is what previously let a failed publish look like a successful one.
     */
    @Test
    void publish_propagatesSendFailure() {
        Order order = Order.builder().orderId("ORD-2").build();
        OutboxMessage message = orderOutbox(order);

        when(orderMessageMapper.toOrderMessage(order, new AppendedEvent(907L, 7L)))
                .thenReturn(org.mockito.Mockito.mock(OrderMessage.class));

        CompletableFuture<SendResult<String, Object>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new RuntimeException("Kafka unavailable"));
        when(kafkaTemplate.send(eq("oms_orders"), eq("ORD-2"), any())).thenReturn(failed);

        CompletableFuture<?> result = messagePublisher.publishAsync(message);
        assertTrue(result.isCompletedExceptionally(), "the failure reaches the relay");
        assertThrows(CompletionException.class, result::join);
    }

    /** SPEC-0026: the send is not awaited here; the relay awaits it, so several can be in flight. */
    @Test
    void publishAsync_returnsBeforeTheBrokerAcknowledges() {
        Order order = Order.builder().orderId("ORD-3").build();
        OutboxMessage message = orderOutbox(order);
        when(orderMessageMapper.toOrderMessage(order, new AppendedEvent(907L, 7L))).thenReturn(org.mockito.Mockito.mock(OrderMessage.class));
        CompletableFuture<SendResult<String, Object>> pending = new CompletableFuture<>();
        when(kafkaTemplate.send(eq("oms_orders"), eq("ORD-3"), any())).thenReturn(pending);

        CompletableFuture<?> result = messagePublisher.publishAsync(message);

        assertFalse(result.isDone(), "not awaited");
        pending.complete(sendResult("oms_orders", "ORD-3"));
        assertTrue(result.isDone() && !result.isCompletedExceptionally(), "completes with the acknowledgement");
    }

    /** SPEC-0099: a redriven command goes out with the dead-letter producer, the raw bytes unchanged. */
    @Test
    void commandRedriveSendUsesDeadLetterTemplate() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, byte[]> deadLetterTemplate = org.mockito.Mockito.mock(KafkaTemplate.class);
        MessagePublisher publisher = new MessagePublisher(kafkaTemplate, deadLetterTemplate,
                orderMessageMapper, executionMessageMapper, orderExecutionMessageMapper, payloadCodec);
        ProducerRecord<String, byte[]> record = new ProducerRecord<>("commands", "ORD-9", new byte[] {0, 1, 2});
        RecordMetadata metadata = new RecordMetadata(new TopicPartition("commands", 2), 41L, 0, 0L, 0, 0);
        when(deadLetterTemplate.send(record)).thenReturn(CompletableFuture.completedFuture(new SendResult<>(record, metadata)));

        RecordMetadata written = publisher.send(record).join();

        verify(deadLetterTemplate).send(record);
        org.junit.jupiter.api.Assertions.assertEquals(2, written.partition());
        org.junit.jupiter.api.Assertions.assertEquals(41L, written.offset());
        org.mockito.Mockito.verifyNoInteractions(kafkaTemplate);
    }

    private OutboxMessage orderOutbox(Order order) {
        return OutboxMessage.builder()
                .id(1L)
                .aggregateType(OutboxMessage.AggregateType.ORDER)
                .messageKey(order.getOrderId())
                .eventId(907L)
                .orderVersion(7L)
                .topic("oms_orders")
                .orderPayload(order)
                .createdAt(Instant.now())
                .build();
    }

    private SendResult<String, Object> sendResult(String topic, String key) {
        RecordMetadata metadata = new RecordMetadata(new TopicPartition(topic, 0), 0L, 1, 0L, 0, 0);
        return new SendResult<>(new ProducerRecord<>(topic, key, null), metadata);
    }
}
