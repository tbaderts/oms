package org.example.oms.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.example.oms.mapper.AvroPayloadCodec;
import org.example.oms.model.OutboxMessage;
import org.example.oms.testsupport.SdkTracing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import io.micrometer.tracing.TraceContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.SpanData;

/** SPEC-0148: the relay's publish span is part of the trace its outbox row names. */
class MessagePublisherTraceTest {

    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN = "00f067aa0ba902b7";
    private static final String STORED = "00-" + TRACE + "-" + SPAN + "-01";
    private static final String NO_PARENT = "0000000000000000";

    private final SdkTracing tracing = new SdkTracing();
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);
    private final MessagePublisher publisher = new MessagePublisher(kafka, null, null, null, null,
            new AvroPayloadCodec(), tracing.observations, new OutboxTraceContext(tracing.tracer));
    /** What was current when the template was called: the parent of its producer span. */
    private final List<TraceContext> atSend = new ArrayList<>();

    @BeforeEach
    void broker() {
        when(kafka.send(any(), any(), any())).thenAnswer(call -> {
            atSend.add(tracing.tracer.currentSpan().context());
            return CompletableFuture.completedFuture(acknowledged());
        });
    }

    @Test
    void thePublishSpanIsAChildOfTheStoredSpan() {
        publisher.publishAsync(row(STORED), "record").join();

        SpanData publish = onlySpan();
        assertThat(publish.getTraceId()).isEqualTo(TRACE);
        assertThat(publish.getParentSpanId()).isEqualTo(SPAN);
        assertThat(atSend).singleElement().satisfies(context -> {
            assertThat(context.traceId()).isEqualTo(TRACE);
            assertThat(context.spanId()).isEqualTo(publish.getSpanId());
        });
        assertThat(tracing.tracer.currentSpan()).as("nothing stays current on the relay's thread").isNull();
    }

    @Test
    void anUnsampledStoredContextIsNotExported() {
        publisher.publishAsync(row("00-" + TRACE + "-" + SPAN + "-00"), "record").join();

        assertThat(tracing.exporter.spans()).isEmpty();
        assertThat(atSend).singleElement().satisfies(context -> {
            assertThat(context.traceId()).isEqualTo(TRACE);
            assertThat(context.sampled()).isFalse();
        });
    }

    @Test
    void aRowWithoutAStoredContextStartsANewTrace() {
        publisher.publishAsync(row(null), "record").join();

        assertThat(onlySpan().getParentSpanId()).isEqualTo(NO_PARENT);
    }

    @Test
    void anInvalidStoredContextStartsANewTrace() {
        publisher.publishAsync(row("garbage"), "record").join();

        assertThat(onlySpan().getParentSpanId()).isEqualTo(NO_PARENT);
    }

    @Test
    void aSecondSendIsInTheSameTrace() {
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")), CompletableFuture.completedFuture(acknowledged()))
                .when(kafka).send(any(), any(), any());
        OutboxMessage row = row(STORED);

        assertThatThrownBy(() -> publisher.publishAsync(row, "record").join()).hasRootCauseMessage("broker down");
        publisher.publishAsync(row, "record").join();

        assertThat(tracing.exporter.spans()).hasSize(2)
                .allSatisfy(span -> assertThat(span.getTraceId()).isEqualTo(TRACE))
                .allSatisfy(span -> assertThat(span.getParentSpanId()).isEqualTo(SPAN));
        assertThat(tracing.exporter.spans()).extracting(span -> span.getStatus().getStatusCode())
                .containsExactly(StatusCode.ERROR, StatusCode.OK);
    }

    private SpanData onlySpan() {
        assertThat(tracing.exporter.spans()).hasSize(1);
        SpanData span = tracing.exporter.spans().getFirst();
        assertThat(span.getName()).isEqualTo("outbox publish orders");
        return span;
    }

    private static OutboxMessage row(String traceParent) {
        return OutboxMessage.builder().id(1L).aggregateType(OutboxMessage.AggregateType.ORDER)
                .aggregateId("ORD-1").orderId("ORD-1").topic("orders").traceParent(traceParent).build();
    }

    private static SendResult<String, Object> acknowledged() {
        return new SendResult<>(null, new RecordMetadata(new TopicPartition("orders", 0), 0, 0, 0, 0, 0));
    }
}
