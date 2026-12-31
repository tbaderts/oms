package org.omslab.streaming.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.omslab.common.model.msg.Execution;
import org.omslab.common.model.msg.OrderMessage;
import org.omslab.common.model.msg.State;
import org.omslab.streaming.StreamingServiceApplication;
import org.omslab.streaming.client.OmsQueryClient;
import org.omslab.streaming.kafka.errors.RecordErrorPolicy;
import org.omslab.streaming.model.ExecutionEvent;
import org.omslab.streaming.model.OrderEvent;
import org.omslab.streaming.model.StreamFilter;
import org.omslab.streaming.security.TestTokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.http.client.ReactorResourceFactory;
import org.springframework.messaging.rsocket.RSocketRequester;
import org.springframework.messaging.rsocket.RSocketStrategies;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.rsocket.metadata.BearerTokenAuthenticationEncoder;
import org.springframework.security.rsocket.metadata.BearerTokenMetadata;
import org.springframework.util.MimeTypeUtils;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import org.testcontainers.utility.DockerImageName;

import io.confluent.kafka.serializers.KafkaAvroSerializer;
import io.rsocket.metadata.WellKnownMimeType;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.kafka.receiver.ReceiverRecord;
import reactor.util.retry.Retry;

/**
 * SPEC-0176: several instances of the service on one Kafka, each a full application context as a process of its own
 * would be. Clients subscribe over RSocket with a token; oms-core is a mock. Every test has topics of its own.
 */
class TwoInstancesIntegrationTest {

    private static final String REGISTRY = "mock://streaming-two-it";
    private static final String STARTING = "The streaming service is starting. Try again in a few seconds.";

    /** A missing topic stays missing, as on the brokers of a real environment. */
    static final ConfluentKafkaContainer kafka = new ConfluentKafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.9.3"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");

    static {
        kafka.start();
    }

    private final String run = UUID.randomUUID().toString().substring(0, 8);
    private final String ordersTopic = "orders-" + run;
    private final String fillsTopic = "fills-" + run;
    private final List<Instance> instances = new ArrayList<>();
    private KafkaProducer<String, byte[]> producer;
    private KafkaAvroSerializer serializer;

    @BeforeEach
    void setUp() {
        producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class));
        serializer = new KafkaAvroSerializer();
        serializer.configure(Map.of("schema.registry.url", REGISTRY, "auto.register.schemas", true), false);
    }

    @AfterEach
    void tearDown() {
        List.copyOf(instances).forEach(Instance::stop);
        producer.close();
        serializer.close();
    }

    /** AC-1 */
    @Test
    void bothSubscribersGetEveryEventInOrder() throws Exception {
        createTopics();
        List<Instance> both = List.of(new Instance().ready(), new Instance().ready());
        List<List<OrderEvent>> orders = both.stream().map(Instance::liveOrders).toList();
        List<List<ExecutionEvent>> fills = both.stream().map(Instance::liveFills).toList();
        await(() -> both.stream().allMatch(Instance::isSubscribed), "all four subscriptions");

        for (long version = 1; version <= 10; version++) {
            for (int order = 0; order < 10; order++) {
                sendOrder(null, "O" + order, version);
                sendFill("O" + order, "O" + order + "-F" + version, version);
            }
        }

        for (int i = 0; i < 2; i++) {
            List<OrderEvent> gotOrders = orders.get(i);
            List<ExecutionEvent> gotFills = fills.get(i);
            await(() -> gotOrders.size() >= 100 && gotFills.size() >= 100, "every event at instance " + i);
            for (int order = 0; order < 10; order++) {
                String orderId = "O" + order;
                assertThat(gotOrders.stream().filter(e -> orderId.equals(e.getOrderId())).map(OrderEvent::getVersion))
                        .containsExactlyElementsOf(LongStream.rangeClosed(1, 10).boxed().toList());
                assertThat(gotFills.stream().filter(e -> orderId.equals(e.getOrderId())).map(ExecutionEvent::getExecId))
                        .containsExactlyElementsOf(IntStream.rangeClosed(1, 10).mapToObj(n -> orderId + "-F" + n).toList());
            }
        }
    }

    /** AC-2 */
    @Test
    void anInstanceThatComesAndGoesCostsTheOtherNothing() throws Exception {
        createTopics();
        Instance stays = new Instance().ready();
        List<OrderEvent> received = stays.liveOrders();
        await(stays::isSubscribed, "the subscription");
        List<String> sent = new CopyOnWriteArrayList<>();
        Thread publisher = Thread.ofVirtual().start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                String orderId = "O" + sent.size();
                sendOrder(null, orderId, 1);
                sent.add(orderId);
                java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(20).toNanos());
            }
        });

        await(() -> sent.size() > 20, "events before the second instance");
        Instance goes = new Instance().ready();
        int whileBothRun = sent.size();
        await(() -> sent.size() > whileBothRun + 20, "events with both");
        goes.stop();
        int afterIt = sent.size();
        await(() -> sent.size() > afterIt + 20, "events after it");
        publisher.interrupt();
        publisher.join();

        await(() -> received.size() >= sent.size(), "every event at the instance that stays");
        assertThat(received).extracting(OrderEvent::getOrderId).containsExactlyInAnyOrderElementsOf(sent);
    }

    /** AC-3 */
    @Test
    void aNewInstanceSendsNoPastEvent() throws Exception {
        createTopics();
        for (int partition = 0; partition < 3; partition++) {
            sendOrder(partition, "PAST" + partition, 1);
        }
        Instance instance = new Instance().ready();
        List<OrderEvent> received = instance.liveOrders();
        await(instance::isSubscribed, "the subscription");

        for (int partition = 0; partition < 3; partition++) {
            sendOrder(partition, "NEW" + partition, 1);
        }
        await(() -> received.size() >= 3, "the new events");
        assertThat(received).extracting(OrderEvent::getOrderId).containsExactlyInAnyOrder("NEW0", "NEW1", "NEW2");
    }

    /** AC-4 */
    @Test
    void readinessFollowsTheReading() throws Exception {
        Instance instance = new Instance();

        assertThat(instance.readiness()).as("the topics do not exist").isEqualTo(503);
        List<String> errors = new CopyOnWriteArrayList<>();
        instance.stream("orders.stream", StreamFilter.liveOnly(), OrderEvent.class).subscribe(e -> { }, e -> errors.add(e.getMessage()));
        instance.stream("executions.stream", StreamFilter.liveOnly(), ExecutionEvent.class).subscribe(e -> { }, e -> errors.add(e.getMessage()));
        await(() -> errors.size() == 2, "both subscriptions refused");
        assertThat(errors).containsOnly(STARTING);

        createTopics();
        instance.ready();
        List<OrderEvent> received = instance.liveOrders();
        await(instance::isSubscribed, "the subscription");
        sendOrder(null, "O1", 1);
        await(() -> !received.isEmpty(), "a live event");
    }

    /** AC-4: the first subscription that is accepted misses nothing after its snapshot. */
    @Test
    void anEventRightAfterTheFirstSnapshotArrives() throws Exception {
        createTopics();
        Instance instance = new Instance();
        Sinks.Empty<Void> released = Sinks.empty();
        List<String> asked = new CopyOnWriteArrayList<>();
        when(instance.omsCore.fetchOrderSnapshot(any(), anyInt(), any())).thenAnswer(call -> {
            asked.add("asked");
            return new OmsQueryClient.OrderSnapshot(released.asMono().thenMany(Flux.empty()), Mono.just(0L));
        });
        List<OrderEvent> received = new CopyOnWriteArrayList<>();
        instance.subscriptions.add(instance.stream("orders.stream", StreamFilter.withSnapshot(), OrderEvent.class)
                .retryWhen(Retry.fixedDelay(600, Duration.ofMillis(50)))
                .subscribe(received::add));

        await(() -> !asked.isEmpty(), "the snapshot asked for");
        for (int partition = 0; partition < 3; partition++) {
            sendOrder(partition, "NEW" + partition, 1);
        }
        released.tryEmitEmpty();

        await(() -> received.size() >= 4, "the end of the snapshot and the three events");
        assertThat(received.getFirst().getEventType()).isEqualTo(OrderEvent.SNAPSHOT_END);
        assertThat(received).extracting(OrderEvent::getOrderId).contains("NEW0", "NEW1", "NEW2");
        assertThat(asked).hasSize(1);
    }

    /** AC-5: also on a partition that had no event since the start, for which the broker has no offset. */
    @Test
    void eventsPublishedWhileTheConsumerWasGoneArrive() throws Exception {
        createTopics();
        Instance instance = new Instance().ready();
        List<OrderEvent> received = instance.liveOrders();
        await(instance::isSubscribed, "the subscription");
        sendOrder(0, "BEFORE", 1);
        await(() -> received.size() == 1, "the event before");

        // As when a dead letter cannot be written: the consumer ends, and is built again after half a second or more.
        instance.breaksOn = "BREAKS";
        sendOrder(0, "BREAKS", 1);
        await(() -> instance.broken > 0, "the consumer ended");
        sendOrder(0, "USED", 1);
        sendOrder(1, "QUIET", 1);
        instance.breaksOn = null;

        await(() -> received.size() >= 4, "the events published meanwhile");
        assertThat(received).extracting(OrderEvent::getOrderId).containsExactlyInAnyOrder("BEFORE", "BREAKS", "USED", "QUIET");
        assertThat(instance.readiness()).isEqualTo(200);
    }

    /** AC-5: away for longer than the consumers' session (45 s), so that they join their group again. */
    @Test
    void eventsPublishedWhileKafkaWasAwayArrive() throws Exception {
        createTopics();
        Instance instance = new Instance().ready();
        List<OrderEvent> orders = instance.liveOrders();
        List<ExecutionEvent> fills = instance.liveFills();
        await(instance::isSubscribed, "both subscriptions");
        sendOrder(0, "BEFORE", 1);
        sendFill("BEFORE", "F0", 1); // the producer has to know both topics, too
        await(() -> orders.size() == 1 && fills.size() == 1, "the events before");

        List<Future<RecordMetadata>> meanwhile = new ArrayList<>();
        kafka.getDockerClient().pauseContainerCmd(kafka.getContainerId()).exec();
        try {
            // The producer holds them until the broker is back.
            meanwhile.add(producer.send(new ProducerRecord<>(ordersTopic, 0, "USED", order("USED", 1))));
            meanwhile.add(producer.send(new ProducerRecord<>(ordersTopic, 1, "QUIET", order("QUIET", 1))));
            for (int partition = 0; partition < 3; partition++) {
                meanwhile.add(producer.send(new ProducerRecord<>(fillsTopic, partition, "USED", fill("USED", "F" + (partition + 1), 1))));
            }
            Thread.sleep(Duration.ofSeconds(50));
        } finally {
            kafka.getDockerClient().unpauseContainerCmd(kafka.getContainerId()).exec();
        }
        for (var sent : meanwhile) {
            sent.get(30, TimeUnit.SECONDS);
        }

        await(() -> orders.size() >= 3 && fills.size() >= 4, "the events published meanwhile");
        assertThat(orders).extracting(OrderEvent::getOrderId).containsExactlyInAnyOrder("BEFORE", "USED", "QUIET");
        assertThat(fills).extracting(ExecutionEvent::getExecId).contains("F0", "F1", "F2", "F3");
        assertThat(instance.readiness()).isEqualTo(200);
        sendOrder(1, "AFTER", 1);
        await(() -> orders.stream().anyMatch(e -> "AFTER".equals(e.getOrderId())), "an event after it");
    }

    /** AC-7 */
    @Test
    void aRecordThatCannotBeDecodedIsParkedOncePerInstance() throws Exception {
        createTopics();
        List<Instance> both = List.of(new Instance().ready(), new Instance().ready());
        List<List<OrderEvent>> orders = both.stream().map(Instance::liveOrders).toList();
        await(() -> both.stream().allMatch(Instance::isSubscribed), "both subscriptions");

        producer.send(new ProducerRecord<>(ordersTopic, 0, "BAD", "not avro at all".getBytes(StandardCharsets.UTF_8))).get(10, TimeUnit.SECONDS);
        sendOrder(0, "NEXT", 1);

        for (List<OrderEvent> received : orders) {
            await(() -> !received.isEmpty(), "the next event at each instance");
            assertThat(received).extracting(OrderEvent::getOrderId).containsExactly("NEXT");
        }
        List<ConsumerRecord<String, byte[]>> dead = deadLetters();
        assertThat(dead).as("one copy for each instance").hasSize(2);
        assertThat(dead).extracting(r -> List.of(header(r, "kafka_dlt-original-topic"), r.key())).containsOnly(List.of(ordersTopic, "BAD"));
    }

    // --- helpers -------------------------------------------------------------------------------

    /** One running instance, with a client connected to it. */
    private final class Instance {
        final OmsQueryClient omsCore = mock(OmsQueryClient.class);
        final List<Disposable> subscriptions = new CopyOnWriteArrayList<>();
        /** The key of the record that ends the consumer, and how often it did. */
        volatile String breaksOn;
        volatile int broken;
        private final ConfigurableApplicationContext context;
        private final RSocketRequester requester;

        Instance() {
            // Arguments outrank application.yml; the builder's properties would not.
            context = new SpringApplicationBuilder(StreamingServiceApplication.class)
                    .initializers(created -> prepare((GenericApplicationContext) created))
                    .run("--server.port=0", "--spring.rsocket.server.port=0",
                            "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
                            "--spring.kafka.properties.schema.registry.url=" + REGISTRY,
                            "--streaming.kafka.topics.orders=" + ordersTopic,
                            "--streaming.kafka.topics.executions=" + fillsTopic);
            requester = RSocketRequester.builder()
                    .rsocketStrategies(context.getBean(RSocketStrategies.class).mutate()
                            .encoder(new BearerTokenAuthenticationEncoder()).build())
                    .websocket(URI.create("ws://localhost:" + port("local.rsocket.server.port") + "/trade-blotter/stream"));
            instances.add(this);
        }

        private void prepare(GenericApplicationContext created) {
            created.getBeanFactory().registerSingleton("withoutTestConfigurations", new WithoutTestConfigurations());
            created.registerBean("testJwtDecoder", ReactiveJwtDecoder.class, TestTokens::decoder, bean -> bean.setPrimary(true));
            // As in a process of its own: closing one context would otherwise close the connections of all.
            created.registerBean("ownNettyResources", ReactorResourceFactory.class, bean -> bean.getPropertyValues()
                    .add("useGlobalResources", false));
            created.registerBean("omsCoreMock", OmsQueryClient.class, () -> omsCore, bean -> bean.setPrimary(true));
            created.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof RecordErrorPolicy policy ? breakable(policy) : bean;
                }
            });
        }

        private RecordErrorPolicy breakable(RecordErrorPolicy policy) {
            RecordErrorPolicy breakable = spy(policy);
            doAnswer(call -> {
                ReceiverRecord<String, byte[]> record = call.getArgument(0);
                if (record.key().equals(breaksOn)) {
                    broken++;
                    return Mono.error(new IllegalStateException("the dead letter could not be written"));
                }
                return call.callRealMethod();
            }).when(breakable).process(any(), any());
            return breakable;
        }

        private String port(String property) {
            return context.getEnvironment().getRequiredProperty(property);
        }

        Instance ready() throws Exception {
            await(() -> readiness() == 200, "the instance ready");
            return this;
        }

        int readiness() throws Exception {
            try (HttpClient http = HttpClient.newHttpClient()) {
                return http.send(HttpRequest.newBuilder(URI.create(
                        "http://localhost:" + port("local.server.port") + "/actuator/health/readiness")).build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode();
            }
        }

        List<OrderEvent> liveOrders() {
            return live("orders.stream", OrderEvent.class);
        }

        List<ExecutionEvent> liveFills() {
            return live("executions.stream", ExecutionEvent.class);
        }

        private <T> List<T> live(String route, Class<T> type) {
            List<T> received = new CopyOnWriteArrayList<>();
            subscriptions.add(stream(route, StreamFilter.liveOnly(), type).subscribe(received::add));
            return received;
        }

        <T> Flux<T> stream(String route, StreamFilter filter, Class<T> type) {
            return requester.route(route)
                    .metadata(new BearerTokenMetadata(TestTokens.token("ra", List.of("*"))),
                            MimeTypeUtils.parseMimeType(WellKnownMimeType.MESSAGE_RSOCKET_AUTHENTICATION.getString()))
                    .data(filter)
                    .retrieveFlux(type);
        }

        /** Whether the service has every live stream of this client: a request travels asynchronously. */
        boolean isSubscribed() {
            var provider = context.getBean(org.omslab.streaming.service.EventStreamProvider.class);
            int attached = ((Sinks.Many<?>) field(provider, "orderEventSink")).currentSubscriberCount()
                    + ((Sinks.Many<?>) field(provider, "executionEventSink")).currentSubscriberCount();
            return attached == subscriptions.size();
        }

        void stop() {
            instances.remove(this);
            subscriptions.forEach(Disposable::dispose);
            requester.dispose();
            context.close();
        }
    }

    private static Object field(Object target, String name) {
        return org.springframework.test.util.ReflectionTestUtils.getField(target, name);
    }

    /** The nested configurations of the other tests are in the scanned package and belong to them. */
    private static final class WithoutTestConfigurations extends TypeExcludeFilter {
        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
            return reader.getAnnotationMetadata().hasAnnotation(TestConfiguration.class.getName());
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof WithoutTestConfigurations;
        }

        @Override
        public int hashCode() {
            return WithoutTestConfigurations.class.hashCode();
        }
    }

    private void createTopics() throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(ordersTopic, 3, (short) 1), new NewTopic(fillsTopic, 3, (short) 1)))
                    .all().get(30, TimeUnit.SECONDS);
        }
    }

    private void sendOrder(Integer partition, String orderId, long version) {
        send(new ProducerRecord<>(ordersTopic, partition, orderId, order(orderId, version)));
    }

    private byte[] order(String orderId, long version) {
        OrderMessage message = new OrderMessage();
        message.setOrderId(orderId);
        message.setRootOrderId(orderId);
        message.setSymbol("AAPL");
        message.setState(State.LIVE);
        message.setVersion(version);
        message.setEventId(900 + version);
        return serializer.serialize(ordersTopic, message);
    }

    private void sendFill(String orderId, String execId, long orderVersion) {
        send(new ProducerRecord<>(fillsTopic, orderId, fill(orderId, execId, orderVersion)));
    }

    private byte[] fill(String orderId, String execId, long orderVersion) {
        Execution fill = Execution.newBuilder().setExecId(execId).setOrderId(orderId).setSymbol("AAPL")
                .setLastQty(BigDecimal.TEN.setScale(8)).setExecType("F").setOrderVersion(orderVersion).build();
        return serializer.serialize(fillsTopic, fill);
    }

    /** Waits for the broker without heeding an interrupt, which only ends the publishing loop. */
    private void send(ProducerRecord<String, byte[]> record) {
        var sent = producer.send(record);
        producer.flush();
        assertThat(sent.isDone()).isTrue();
    }

    private List<ConsumerRecord<String, byte[]>> deadLetters() {
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-dlt-" + run,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class))) {
            consumer.subscribe(List.of(ordersTopic + ".oms-streaming-service.DLT"));
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (System.nanoTime() < deadline && found.size() < 2) {
                consumer.poll(Duration.ofMillis(250)).forEach(found::add);
            }
            consumer.poll(Duration.ofMillis(500)).forEach(found::add); // no third one
        }
        return found;
    }

    private static String header(ConsumerRecord<?, ?> record, String key) {
        return new String(record.headers().lastHeader(key).value(), StandardCharsets.UTF_8);
    }

    private static void await(Callable<Boolean> condition, String what) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.call()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            Thread.sleep(50);
        }
    }
}
