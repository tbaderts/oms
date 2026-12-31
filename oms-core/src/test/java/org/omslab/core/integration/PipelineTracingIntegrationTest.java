package org.omslab.core.integration;

import static org.omslab.core.integration.CapturingSpanExporter.attribute;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.omslab.common.model.msg.CommandHeader;
import org.omslab.common.model.msg.Execution;
import org.omslab.common.model.msg.ExecutionCreateCmd;
import org.omslab.core.OmsApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.filter.ServerHttpObservationFilter;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0082: what oms-core's traces and metrics show of a command's processing. Below the entry span
 * (the HTTP server span or the Kafka consumer span) there is a processor span, a {@code pipeline
 * <name>} span and one {@code task <name>} span per task; failures are errors on those spans; the
 * outbox relay's publish span carries the order and correlation ids; and no metric is tagged with an
 * id.
 */
@Import(PipelineTracingIntegrationTest.CapturingExporterConfig.class)
class PipelineTracingIntegrationTest extends AbstractFillFlowIntegrationTest {

    /**
     * Imported by this class only. It is deliberately not a {@code @Configuration} or
     * {@code @TestConfiguration}, which component scanning would find and add to every test context,
     * breaking TelemetryConfigurationTest's "nothing exported by default".
     */
    static class CapturingExporterConfig {
        @Bean
        CapturingSpanExporter capturingSpanExporter() {
            return new CapturingSpanExporter();
        }
    }

    private static final String TOPIC = "commands-pipeline-tracing";

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("pipeline_tracing", TOPIC);
        registry.add("spring.kafka.consumer.group-id", () -> "oms-pipeline-tracing");
        registry.add("TRACING_SAMPLING_PROBABILITY", () -> "1.0");
        registry.add("management.opentelemetry.tracing.export.schedule-delay", () -> "200ms");
    }

    @Autowired CapturingSpanExporter exporter;
    @Autowired MeterRegistry meterRegistry;
    @Value("${kafka.order-topic}") String orderTopic;

    private static final String HTTP_SPAN = "http post /api/command/execute";

    @Test
    void httpOrderCreateTracesProcessorPipelineAndTasks() throws Exception {
        String correlationId = "CORR-" + UUID.randomUUID();
        String orderId = postOrderCreate(correlationId, "\"price\":170,");

        SpanData pipeline = exporter.await(
                s -> s.getName().equals("pipeline OrderCreationPipeline")
                        && correlationId.equals(attribute(s, "oms.correlation_id")),
                TIMEOUT, "the creation pipeline span for " + correlationId);
        assertEquals(orderId, attribute(pipeline, "oms.order_id"));
        assertEquals("OrderCreateCmd", attribute(pipeline, "oms.command_type"));
        assertEquals("success", attribute(pipeline, "outcome"));

        SpanData http = exporter.await(
                s -> s.getName().equals(HTTP_SPAN) && s.getTraceId().equals(pipeline.getTraceId()),
                TIMEOUT, "the HTTP server span in the pipeline's trace");
        assertEquals(SpanKind.SERVER, http.getKind());
        SpanData processor = processorSpan(pipeline, "OrderCreateCommandProcessor");
        assertTrue(exporter.isAncestor(http, processor), "HTTP span is not an ancestor of the processor span");

        assertTasksUnder(pipeline, CREATE_TASKS);
    }

    @Test
    void kafkaExecutionTracesUnderConsumerSpan() throws Exception {
        String orderId = createLiveOrder();
        String correlationId = "CORR-" + UUID.randomUUID();
        CommandHeader header = TestCommands.header();
        header.setCorrelationId(correlationId);
        var execution = Execution.newBuilder().setSymbol("AAPL")
                .setExecId("EXE-" + UUID.randomUUID())
                .setOrderId(orderId)
                .setLastQty(new BigDecimal("10").setScale(4, RoundingMode.HALF_UP))
                .setLastPx(new BigDecimal("170").setScale(4, RoundingMode.HALF_UP))
                .setExecType("F")
                .setLastMkt("XSIM")
                .setTransactTime(Instant.now())
                .build();
        send(orderId, new ExecutionCreateCmd(header, execution));

        SpanData pipeline = exporter.await(
                s -> s.getName().equals("pipeline ExecutionProcessingPipeline")
                        && correlationId.equals(attribute(s, "oms.correlation_id")),
                TIMEOUT, "the execution pipeline span for " + correlationId);
        assertEquals(orderId, attribute(pipeline, "oms.order_id"));
        assertEquals("ExecutionCreateCmd", attribute(pipeline, "oms.command_type"));

        SpanData consumer = exporter.await(
                s -> s.getKind() == SpanKind.CONSUMER && s.getTraceId().equals(pipeline.getTraceId())
                        && TOPIC.equals(attribute(s, "messaging.source.name")),
                TIMEOUT, "the Kafka consumer span in the pipeline's trace");
        SpanData processor = processorSpan(pipeline, "ExecutionCommandProcessor");
        assertTrue(exporter.isAncestor(consumer, processor), "consumer span is not an ancestor of the processor span");

        assertTasksUnder(pipeline, EXECUTION_TASKS);
    }

    @Test
    void failedTaskMarksSpansAsError() throws Exception {
        String correlationId = "CORR-" + UUID.randomUUID();
        // A limit order without a price passes the API schema and fails in ValidateOrderTask.
        postOrderCreateExpectingRefusal(correlationId);

        SpanData pipeline = exporter.await(
                s -> s.getName().equals("pipeline OrderCreationPipeline")
                        && correlationId.equals(attribute(s, "oms.correlation_id")),
                TIMEOUT, "the failed creation pipeline span for " + correlationId);
        assertEquals(StatusCode.ERROR, pipeline.getStatus().getStatusCode());
        assertEquals("failure", attribute(pipeline, "outcome"));

        SpanData validate = exporter.childrenOf(pipeline).stream()
                .filter(s -> s.getName().equals("task ValidateOrderTask"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no ValidateOrderTask span under the pipeline"));
        assertEquals(StatusCode.ERROR, validate.getStatus().getStatusCode());
        assertEquals("failure", attribute(validate, "outcome"));
        EventData exception = validate.getEvents().stream()
                .filter(e -> e.getName().equals("exception"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no exception event on the task span"));
        String type = exception.getAttributes().get(AttributeKey.stringKey("exception.type"));
        assertTrue(type != null && type.endsWith("TaskFailureException"), "exception.type was " + type);

        // The spans around the failure still closed. The SDK exports only ended spans, so being
        // captured is the proof: the processor span above the pipeline, and the HTTP server span
        // that holds it, both in the failing trace.
        SpanData processor = processorSpan(pipeline, "OrderCreateCommandProcessor");
        SpanData http = exporter.await(
                s -> s.getName().equals(HTTP_SPAN) && s.getTraceId().equals(pipeline.getTraceId()),
                TIMEOUT, "the HTTP server span of the failing trace");
        assertTrue(exporter.isAncestor(http, processor), "HTTP span is not an ancestor of the processor span");
        // And every task the pipeline reached before stopping has an ended span: the tasks before
        // ValidateOrderTask and ValidateOrderTask itself.
        List<String> tasks = exporter.childrenOf(pipeline).stream()
                .filter(s -> s.getName().startsWith("task "))
                .map(s -> attribute(s, "oms.task"))
                .toList();
        assertTrue(tasks.contains("ValidateOrderTask"), "tasks: " + tasks);
        assertFalse(tasks.contains("PersistOrderTask"), "the pipeline stops on failure; tasks: " + tasks);
    }

    @Test
    void processorAndPipelineTimersRegistered() throws Exception {
        postOrderCreate("CORR-" + UUID.randomUUID(), "\"price\":170,");
        postOrderCreateExpectingRefusal("CORR-" + UUID.randomUUID());

        assertTrue(meterRegistry.find("oms.order-create-processor.process").timer() != null,
                "processor @Observed timer missing: annotation observations are not enabled");
        assertTrue(count("oms.pipeline", "oms.pipeline", "OrderCreationPipeline", "outcome", "success") >= 1);
        assertTrue(count("oms.pipeline", "oms.pipeline", "OrderCreationPipeline", "outcome", "failure") >= 1);
        assertTrue(count("oms.task", "oms.task", "ValidateOrderTask", "outcome", "success") >= 1);
        assertTrue(count("oms.task", "oms.task", "ValidateOrderTask", "outcome", "failure") >= 1);
        assertTrue(meterRegistry.find("oms.task").tag("error", "TaskFailureException").timer() != null,
                "no task timer tagged with the failure's error class");
    }

    /** Tag keys that would mean an id became a metric label. */
    private static final Set<String> ID_KEYS = Set.of(
            "orderId", "order_id", "oms.order_id", "clOrdId", "cl_ord_id", "execId", "exec_id",
            "correlationId", "correlation_id", "oms.correlation_id", "commandId", "command_id",
            "causationId", "message_key", "oms.message_key", "rootOrderId");

    /**
     * Upper bound of distinct values per tag key, by the kind of value it holds. Exact where the
     * set is closed (3 pipelines, 4 outcomes); elsewhere the real count plus headroom, so adding a
     * task or command does not break the guard while an id leaking into a tag (one value per order)
     * still does: 19 distinct task names across the three pipelines today (25 allowed), 9 Kafka
     * command types plus the HTTP-only ones (12), a few exception classes (10), and the event kinds
     * (exactly the `Event` enum, SPEC-0023). A meter may have its own bound: the instrument sync's
     * outcomes are exactly its enum (SPEC-0182). Any other key
     * (topic, class, method, aggregate type, state, …) is a small fixed set (20).
     */
    private static final Map<String, Integer> BOUNDS = Map.of(
            "oms.pipeline", 3,
            "oms.task", 25,
            "oms.command_type", 12,
            "outcome", 4,
            "oms.instrument_sync.runs|outcome", org.omslab.core.service.instrument.InstrumentSync.Outcome.values().length,
            "error", 10,
            "event", org.omslab.core.model.Event.values().length);

    private static final Pattern ID_VALUE = Pattern.compile(
            "^(ORD-.*|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-.*|[0-9A-HJKMNP-TV-Z]{26}|CORR-.*|EXE-.*|CL-.*)$");

    @Test
    void noIdLikeMetricTags() throws Exception {
        postOrderCreate("CORR-" + UUID.randomUUID(), "\"price\":170,");
        postOrderCreateExpectingRefusal("CORR-" + UUID.randomUUID());

        Map<String, Set<String>> valuesByNameAndKey = new HashMap<>();
        for (Meter meter : meterRegistry.getMeters()) {
            String name = meter.getId().getName();
            if (!name.startsWith("oms.") && !name.startsWith("task.")) {
                continue;
            }
            for (Tag tag : meter.getId().getTags()) {
                assertFalse(ID_KEYS.contains(tag.getKey()), () -> "id tag " + tag.getKey() + " on " + name);
                assertFalse(ID_VALUE.matcher(tag.getValue()).matches(),
                        () -> "id-like value " + tag.getValue() + " for " + tag.getKey() + " on " + name);
                valuesByNameAndKey.computeIfAbsent(name + "|" + tag.getKey(), k -> new HashSet<>()).add(tag.getValue());
            }
        }
        assertTrue(valuesByNameAndKey.keySet().stream().anyMatch(k -> k.startsWith("oms.pipeline|")),
                "no oms.pipeline meters to check");
        valuesByNameAndKey.forEach((nameAndKey, values) -> {
            String key = nameAndKey.substring(nameAndKey.indexOf('|') + 1);
            int bound = BOUNDS.getOrDefault(nameAndKey, BOUNDS.getOrDefault(key, 20));
            assertTrue(values.size() <= bound,
                    () -> nameAndKey + " has " + values.size() + " values (bound " + bound + "): " + values);
        });
    }

    @Test
    void outboxPublishSpanCarriesCorrelationId() throws Exception {
        String correlationId = "CORR-" + UUID.randomUUID();
        String orderId = postOrderCreate(correlationId, "\"price\":170,");

        SpanData publish = exporter.await(
                s -> s.getName().equals("outbox publish " + orderTopic)
                        && correlationId.equals(attribute(s, "oms.correlation_id")),
                TIMEOUT, "the outbox publish span for " + correlationId);
        assertEquals(orderId, attribute(publish, "oms.order_id"));
        assertEquals(orderTopic, attribute(publish, "topic"));

        SpanData send = exporter.await(
                s -> s.getKind() == SpanKind.PRODUCER && s.getTraceId().equals(publish.getTraceId())
                        && s.getParentSpanId().equals(publish.getSpanId()),
                TIMEOUT, "the Kafka producer span under the publish span");
        assertEquals(orderTopic, attribute(send, "messaging.destination.name"));

        SpanData pipeline = exporter.await(
                s -> s.getName().equals("pipeline OrderCreationPipeline")
                        && correlationId.equals(attribute(s, "oms.correlation_id")),
                TIMEOUT, "the command's pipeline span for " + correlationId);
        assertEquals(pipeline.getTraceId(), publish.getTraceId(), "the publish is in the command's trace (SPEC-0148)");
    }

    /** The processor's @Observed span on the pipeline's parent chain. */
    private SpanData processorSpan(SpanData pipeline, String processorClass) {
        SpanData current = pipeline;
        while (true) {
            SpanData parent = exporter.parentOf(current)
                    .orElseThrow(() -> new AssertionError("no " + processorClass + " span above the pipeline span"));
            String clazz = attribute(parent, "class");
            if (clazz != null && clazz.endsWith(processorClass)) {
                assertEquals("process", attribute(parent, "method"));
                return parent;
            }
            current = parent;
        }
    }

    /** The tasks of OrderCreateCommandProcessor's pipeline. */
    private static final Set<String> CREATE_TASKS = Set.of(
            "CheckExpectedOrderVersionTask", "ValidateOrderTask", "AssignOrderIdTask",
            "AssignExpireTimeTask", // SPEC-0089
            "SetOrderStateTask", "PersistOrderTask", "PublishOrderEventTask");

    /** The tasks of ExecutionCommandProcessor's pipeline. */
    private static final Set<String> EXECUTION_TASKS = Set.of(
            "DeduplicateCommandTask", "DeduplicateExecutionTask", // SPEC-0135
            "CheckExpectedOrderVersionTask", "ValidateExecutionTask",
            "CalculateOrderQuantitiesTask", "DetermineOrderStateTask", "PersistExecutionTask",
            "UpdateOrderTask", "PublishExecutionEventTask", "StageOrderExecutionTask",
            // SPEC-0022: the ripple to the client order, skipped for a standalone order but still a span
            "RippleToParentTask");

    /**
     * Exactly one task span per task of the pipeline (a successful run reaches every task), each a
     * direct child of the pipeline span.
     */
    private void assertTasksUnder(SpanData pipeline, Set<String> expectedTasks) {
        List<SpanData> tasks = exporter.childrenOf(pipeline).stream()
                .filter(s -> s.getName().startsWith("task "))
                .toList();
        List<String> names = tasks.stream().map(t -> attribute(t, "oms.task")).toList();
        assertEquals(expectedTasks.size(), names.size(), "task spans under " + pipeline.getName() + ": " + names);
        assertEquals(expectedTasks, Set.copyOf(names), "task spans under " + pipeline.getName());
        tasks.forEach(t -> {
            assertEquals(t.getName().substring("task ".length()), attribute(t, "oms.task"));
            assertTrue(Set.of("success", "skipped", "warning").contains(attribute(t, "outcome")),
                    t.getName() + " outcome " + attribute(t, "outcome"));
        });
    }

    private String postOrderCreate(String correlationId, String priceJson) throws Exception {
        String body = mockMvcWithObservation()
                .perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderCreateJson(correlationId, priceJson)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        return JsonMapper.builder().build().readTree(body).get("id").asString();
    }

    private void postOrderCreateExpectingRefusal(String correlationId) throws Exception {
        int status = mockMvcWithObservation()
                .perform(post("/api/command/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderCreateJson(correlationId, "")))
                .andReturn()
                .getResponse()
                .getStatus();
        assertTrue(status >= 400, "a limit order without a price was accepted: " + status);
    }

    private static String orderCreateJson(String correlationId, String priceJson) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"correlationId\":\"" + correlationId + "\","
                + "\"order\":{\"sessionId\":\"SES-TRC\",\"clOrdId\":\"CL-" + UUID.randomUUID() + "\","
                + "\"symbol\":\"AAPL\",\"account\":\"ACC-TRC\",\"ordType\":\"LIMIT\"," + priceJson
                + "\"orderQty\":100,\"side\":\"BUY\"}}";
    }

    private double count(String name, String... tags) {
        var timer = meterRegistry.find(name).tags(tags).timer();
        return timer == null ? 0 : timer.count();
    }

    /** MockMvc with the HTTP server observation filter, which a plain context setup leaves out. */
    private MockMvc mockMvcWithObservation() {
        DefaultMockMvcBuilder builder = MockMvcBuilders.webAppContextSetup(webApplicationContext);
        webApplicationContext.getBeansOfType(FilterRegistrationBean.class).values().stream()
                .map(FilterRegistrationBean::getFilter)
                .filter(ServerHttpObservationFilter.class::isInstance)
                .forEach(builder::addFilters);
        return builder.build();
    }

    @SuppressWarnings("unused")
    private static final Class<?> APP = OmsApplication.class;
}
