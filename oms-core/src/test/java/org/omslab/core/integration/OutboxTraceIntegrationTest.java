package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.omslab.core.integration.CapturingSpanExporter.attribute;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.SerializationException;
import org.omslab.common.model.State;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.core.admin.OutboxRedriveService;
import org.omslab.core.model.OutboxMessage;
import org.omslab.core.repository.OutboxRepository;
import org.omslab.core.service.MessagePublisher;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.setup.DefaultMockMvcBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.filter.ServerHttpObservationFilter;

import io.opentelemetry.sdk.trace.data.SpanData;
import tools.jackson.databind.json.JsonMapper;

/**
 * SPEC-0148: a command and what the relay publishes for it are one trace, sampled once. Each test sends its
 * own {@code traceparent}; roots are always sampled here, so a publish that decided for itself would show.
 */
@Import(OutboxTraceIntegrationTest.CapturingExporterConfig.class)
class OutboxTraceIntegrationTest extends AbstractFillFlowIntegrationTest {

    /** Not a {@code @Configuration}, which component scanning would add to every test context. */
    static class CapturingExporterConfig {
        @Bean
        CapturingSpanExporter capturingSpanExporter() {
            return new CapturingSpanExporter();
        }
    }

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("outbox_trace", "commands-outbox-trace");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-outbox-trace");
        registry.add("TRACING_SAMPLING_PROBABILITY", () -> "1.0");
        registry.add("management.opentelemetry.tracing.export.schedule-delay", () -> "200ms");
    }

    @Autowired CapturingSpanExporter exporter;
    @Autowired OutboxRepository outbox;
    @Autowired OutboxRedriveService redrives;
    @Autowired JdbcTemplate jdbc;
    @Autowired ConsumerFactory<Object, Object> consumerFactory;
    @MockitoSpyBean MessagePublisher publisher;
    @Value("${kafka.order-topic}") String orderTopic;
    @Value("${kafka.execution-topic}") String executionTopic;

    /** AC-1 */
    @Test
    void aRestCommandsPublishSpanIsInItsTrace() throws Exception {
        String trace = newTraceId();
        String orderId = create(trace, "01");

        SpanData publish = publishSpan(trace, orderTopic);
        assertThat(attribute(publish, "oms.order_id")).isEqualTo(orderId);
        SpanData parent = exporter.await(s -> s.getSpanId().equals(publish.getParentSpanId()), TIMEOUT, "the publish span's parent");
        assertThat(parent.getTraceId()).isEqualTo(trace);
        assertThat(parent.getName()).as("the task that staged the row").startsWith("task ");
        assertThat(publishedTraceparent(orderId, 1)).startsWith("00-" + trace + "-").endsWith("-01");
    }

    /** AC-2 */
    @Test
    void aKafkaCommandsTraceReachesThePublishedRecord() throws Exception {
        String orderId = create(newTraceId(), "01");
        String trace = newTraceId();

        accept(orderId, trace);

        assertThat(publishedTraceparent(orderId, 2)).startsWith("00-" + trace + "-").endsWith("-01");
    }

    /** AC-3 */
    @Test
    void anUnsampledCommandExportsNoPublishSpan() throws Exception {
        String trace = newTraceId();
        String orderId = create(trace, "00");
        assertThat(publishedTraceparent(orderId, 1)).startsWith("00-" + trace + "-").endsWith("-00");

        exportedUpToNow();
        assertThat(exporter.inTrace(trace)).isEmpty();
        assertThat(exporter.spans()).noneMatch(s -> orderId.equals(attribute(s, "oms.order_id")));
    }

    /** AC-4 */
    @Test
    void everyRowOfAFillIsPublishedInTheFillsTrace() throws Exception {
        String createTrace = newTraceId();
        String acceptTrace = newTraceId();
        String orderId = create(createTrace, "01");
        accept(orderId, acceptTrace);
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");
        String trace = newTraceId();

        MockHttpServletResponse filled = execute(trace, "01", "{\"type\":\"ExecutionCreateCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\""
                + UUID.randomUUID() + "\",\"execution\":{\"symbol\":\"AAPL\",\"execId\":\"" + orderId + "-E1\",\"orderId\":\"" + orderId
                + "\",\"lastQty\":10,\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}");
        assertThat(filled.getStatus()).as(filled.getContentAsString()).isEqualTo(201);

        publishSpan(trace, orderTopic);
        publishSpan(trace, executionTopic);
        awaitUntil(() -> rowsOf(orderId).isEmpty(), "every row of the fill published");
        exportedUpToNow();
        Set<String> topics = exporter.inTrace(trace).stream().filter(s -> s.getName().startsWith("outbox publish "))
                .map(s -> attribute(s, "topic")).collect(Collectors.toSet());
        assertThat(topics).as("the order, the execution and the fill with its order").hasSize(3);
        assertThat(exporter.spans()).filteredOn(s -> s.getName().startsWith("outbox publish ") && orderId.equals(attribute(s, "oms.order_id")))
                .as("no publish of the order in a trace of its own")
                .allSatisfy(s -> assertThat(s.getTraceId()).isIn(createTrace, acceptTrace, trace));
    }

    /** AC-5 */
    @Test
    void aRowWrittenBeforeTheChangeIsPublished() throws Exception {
        String trace = newTraceId();
        String orderId = create(trace, "01");
        publishSpan(trace, orderTopic);
        awaitUntil(() -> rowsOf(orderId).isEmpty(), "the create's row published");

        jdbc.update("insert into outbox (id, aggregate_type, message_key, order_id, topic, event_id, order_version, created_at, attempts) "
                + "values (nextval('outbox_seq'), 'ORDER', ?, ?, ?, 901, 1, now(), 0)", orderId, orderId, orderTopic);

        SpanData publish = exporter.await(s -> s.getName().equals("outbox publish " + orderTopic)
                && orderId.equals(attribute(s, "oms.order_id")) && !s.getTraceId().equals(trace), TIMEOUT, "a publish in another trace");
        assertThat(publish.getParentSpanContext().isValid()).as("a new trace").isFalse();
        awaitUntil(() -> rowsOf(orderId).isEmpty(), "the row published and removed");
    }

    /** AC-8 */
    @Test
    void aRedrivenRowIsPublishedInItsCommandsTrace() throws Exception {
        String orderId = create(newTraceId(), "01");
        awaitUntil(() -> rowsOf(orderId).isEmpty(), "the create's row published");
        AtomicBoolean refusing = new AtomicBoolean(true);
        doAnswer(call -> refusing.get()
                ? CompletableFuture.failedFuture(new SerializationException("unknown field"))
                : call.callRealMethod())
                .when(publisher).publishAsync(argThat(row -> row != null && orderId.equals(row.getMessageKey())), any());
        String trace = newTraceId();
        accept(orderId, trace);
        awaitUntil(() -> rowsOf(orderId).stream().anyMatch(OutboxMessage::isParked), "the accept parked");
        OutboxMessage parked = rowsOf(orderId).getFirst();
        assertThat(parked.getTraceParent()).startsWith("00-" + trace + "-").endsWith("-01");

        refusing.set(false);
        redrives.redrive(parked.getId(), "ops-1");

        SpanData publish = publishSpan(trace, orderTopic);
        assertThat(publish.getParentSpanId()).isEqualTo(parked.getTraceParent().split("-")[2]);
    }

    /** AC-9 */
    @Test
    void aRefusedCommandStoresNothing() throws Exception {
        String orderId = create(newTraceId(), "01");
        accept(orderId, newTraceId());
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");
        awaitUntil(() -> rowsOf(orderId).isEmpty(), "the applied commands' rows published");
        String trace = newTraceId();

        MockHttpServletResponse refused = execute(trace, "01", "{\"type\":\"OrderAcceptCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\""
                + UUID.randomUUID() + "\",\"orderId\":\"" + orderId + "\"}");

        assertThat(refused.getStatus()).as(refused.getContentAsString()).isBetween(400, 499);
        assertThat(rowsOf(orderId)).isEmpty();
        exportedUpToNow();
        assertThat(exporter.inTrace(trace)).as("the command was traced").isNotEmpty()
                .noneMatch(s -> s.getName().startsWith("outbox publish "));
    }

    // --- helpers -------------------------------------------------------------------------------

    private String create(String trace, String flags) throws Exception {
        MockHttpServletResponse created = execute(trace, flags, "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{"
                + "\"sessionId\":\"SES-OTR\",\"clOrdId\":\"CL-" + UUID.randomUUID() + "\",\"symbol\":\"AAPL\",\"account\":\"ACC-PRJ\","
                + "\"ordType\":\"LIMIT\",\"price\":170,\"orderQty\":100,\"side\":\"BUY\"}}");
        assertThat(created.getStatus()).as(created.getContentAsString()).isEqualTo(201);
        return JsonMapper.shared().readTree(created.getContentAsString()).get("id").asString();
    }

    /** Sends a command through the HTTP observation filter, which a plain MockMvc leaves out. */
    private MockHttpServletResponse execute(String trace, String flags, String body) throws Exception {
        DefaultMockMvcBuilder builder = MockMvcBuilders.webAppContextSetup(webApplicationContext);
        webApplicationContext.getBeansOfType(FilterRegistrationBean.class).values().stream()
                .map(FilterRegistrationBean::getFilter)
                .filter(ServerHttpObservationFilter.class::isInstance)
                .forEach(builder::addFilters);
        return builder.build()
                .perform(post("/api/command/execute").header("traceparent", traceparent(trace, flags))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    private void accept(String orderId, String trace) throws Exception {
        var record = new ProducerRecord<String, Object>(commandTopic, orderId, new OrderAcceptCmd(TestCommands.header(), orderId));
        record.headers().add("traceparent", traceparent(trace, "01").getBytes(StandardCharsets.UTF_8));
        TestCommands.commandTemplate(producerFactory).send(record).get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    }

    private SpanData publishSpan(String trace, String topic) throws InterruptedException {
        return exporter.await(s -> s.getName().equals("outbox publish " + topic) && s.getTraceId().equals(trace),
                TIMEOUT, "outbox publish " + topic + " in trace " + trace);
    }

    /** Spans are exported in the order they end: once a later command's publish is here, so is all before it. */
    private void exportedUpToNow() throws Exception {
        String later = newTraceId();
        create(later, "01");
        publishSpan(later, orderTopic);
    }

    /** The {@code traceparent} header of the order's message with this event id. */
    private String publishedTraceparent(String orderId, long version) {
        Properties fromStart = TestCommands.avroValues();
        fromStart.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (Consumer<Object, Object> consumer = consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, fromStart)) {
            consumer.subscribe(List.of(orderTopic));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(200))) {
                    if (record.value() instanceof OrderMessage message && orderId.equals(message.getOrderId())
                            && message.getVersion() == version) {
                        return new String(record.headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8);
                    }
                }
            }
        }
        throw new AssertionError("no message " + version + " of " + orderId);
    }

    private List<OutboxMessage> rowsOf(String orderId) {
        return outbox.findAll().stream().filter(row -> orderId.equals(row.getMessageKey())).toList();
    }

    private static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private static String traceparent(String trace, String flags) {
        return "00-" + trace + "-" + newTraceId().substring(16) + "-" + flags;
    }
}
