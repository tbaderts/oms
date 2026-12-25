package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.example.common.model.State;
import org.example.common.model.cmd.ExecutionCreateCmd;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.common.model.msg.OrderMessage;
import org.example.oms.model.CommandLogEntry;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.repository.CommandLogRepository;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.repository.OrderRepository;
import org.example.oms.service.OrderReplayService;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.example.oms.service.command.CommandOrigin;
import org.example.oms.service.endofday.EndOfDayScheduler;
import org.example.oms.service.leadership.Leadership;
import org.example.oms.service.leadership.Role;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0048: oms-core runs correctly as several instances on one database and one broker.
 *
 * <p>This class's context and a second instance share a world of their own (database, command topic
 * and consumer group). Tests about leadership changes start further instances in worlds of their
 * own, so the instance that is stopped is never this test's own context.
 */
class TwoInstanceIntegrationTest extends AbstractFillFlowIntegrationTest {

    @DynamicPropertySource
    static void isolated(DynamicPropertyRegistry registry) {
        isolate("two", "commands-two");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-two");
    }

    private static ConfigurableApplicationContext second;

    @Autowired Environment environment;
    @Autowired ConsumerFactory<Object, Object> consumerFactory;
    @Autowired OrderReplayService orderReplayService;
    @Autowired org.example.oms.repository.OrderEventRepository orderEventRepository;
    @Autowired org.example.oms.mapper.OrderMessageMapper orderMessageMapper;
    @Autowired org.example.oms.mapper.ExecutionMessageMapper executionMessageMapper;
    @Autowired org.example.oms.mapper.AvroPayloadCodec payloadCodec;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired CommandDispatcher commandDispatcher;
    @Autowired org.example.oms.service.command.HeldKeys heldKeys;
    @Autowired org.example.kafka.errors.DeadLetters deadLetters;

    @BeforeEach
    void startSecondInstance() {
        if (second == null) {
            second = SecondInstance.start(environment, Map.of());
        }
    }

    @AfterAll
    static void stopSecondInstance() {
        if (second != null) {
            second.close();
            second = null;
        }
    }

    /** AC-1: ten fills on one order at once all apply: they wait on the order's row lock, none fails. */
    @Test
    void tenConcurrentFillsAllApply() throws Exception {
        String orderId = createLiveOrder();
        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            List<CompletableFuture<Integer>> fills = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                String execId = orderId + "-C" + i;
                fills.add(CompletableFuture.supplyAsync(() -> {
                    try {
                        return postFill(execId, orderId, "10", null);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }, pool));
            }
            for (CompletableFuture<Integer> fill : fills) {
                assertEquals(201, fill.get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS), "every fill applies; none is a 409 conflict");
            }
        } finally {
            pool.shutdownNow();
        }

        var order = orderRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(State.FILLED, order.getState());
        assertEquals(0, new BigDecimal("100").compareTo(order.getCumQty()));
        assertEquals(10, executionCount(orderId));
        assertTrue(orderReplayService.isContiguous(orderId), "versions contiguous: no conflict, no gap");
    }

    /** SPEC-0149 AC-8: a hold is in the database, so the instance that did not dead-letter the command knows it too. */
    @Test
    void aHoldWrittenByOneInstanceHoldsOnTheOther() throws Exception {
        String orderId = createLiveOrder();
        var position = new org.example.oms.service.command.RecordPosition("commands-two", 0, 1_000_000L);
        heldKeys.hold(position, orderId, "Boom", null);
        var cancel = new org.example.common.model.cmd.OrderCancelRequestCmd().orderId(orderId);
        cancel.setType("OrderCancelRequestCmd");
        cancel.setCommandId(java.util.UUID.randomUUID().toString());
        CommandDispatcher other = second.getBean(CommandDispatcher.class);

        var held = org.junit.jupiter.api.Assertions.assertThrows(org.example.oms.service.command.KeyHeldException.class,
                () -> other.dispatch(cancel, CommandOrigin.rest("it", Instant.now())));

        assertEquals(position, held.getHeldBehind());
        heldKeys.release(position);
        assertTrue(other.dispatch(cancel, CommandOrigin.rest("it", Instant.now()))
                instanceof org.example.oms.service.command.CommandDispatch.Applied, "applied once released");
    }

    /**
     * AC-3: one relay leader at a time. The follower claims nothing, even for a message it staged
     * itself. When the leader stops, the other takes over within 10 seconds (SPEC-0048) and publishes
     * what was staged meanwhile. The 10 s promise is held on the handover itself, from the old leader's
     * lock being released to the new one holding it; the new leader's first send and the read of its
     * record get {@link TestWindows#PATIENT} (SPEC-0113 D12).
     */
    @Test
    void exactlyOneRelayLeaderAndTakeover() throws Exception {
        ConfigurableApplicationContext first = SecondInstance.startIsolated(environment, "takeover", Map.of());
        ConfigurableApplicationContext other = null;
        try {
            Await.until("the first instance leads its world", TestWindows.PATIENT, () -> relayLeader(first));
            other = SecondInstance.startIsolated(environment, "takeover", Map.of());
            ConfigurableApplicationContext follower = other;

            try (Consumer<Object, Object> orders = TestConsumers.atEnd(consumerFactory, "orders")) {
                String publishedByLeader = create(follower);
                awaitPublished(orders, publishedByLeader);
                // A few more polls and nudges, watched: the follower must not take over or drain.
                Await.holdsFor("the first instance stays the only relay leader and the follower drains nothing",
                        TestWindows.QUIET, () -> relayLeader(first) && !relayLeader(follower) && drains(follower) == 0.0);
                assertTrue(relayLeader(first));
                assertFalse(relayLeader(follower), "exactly one relay leader");
                assertEquals(0.0, drains(follower), "the follower claimed nothing, not even the message it staged");
                assertTrue(drains(first) > 0, "the leader published it");

                first.close(); // returns once the context is closed: its leadership lock is released
                long released = System.nanoTime();
                // Staged during the takeover, off this thread, so the handover measured below is the
                // lock changing hands and nothing else.
                CompletableFuture<String> stagedDuringTakeover = CompletableFuture.supplyAsync(() -> create(follower));
                Await.until("the other instance takes over the relay", TestWindows.PATIENT, () -> relayLeader(follower));
                long handoverMillis = (System.nanoTime() - released) / 1_000_000;
                assertTrue(handoverMillis <= TestWindows.HANDOVER.toMillis(),
                        "the relay changed hands in " + handoverMillis + " ms, over SPEC-0048's " + TestWindows.HANDOVER);
                awaitPublished(orders, stagedDuringTakeover.get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS));
            }
        } finally {
            first.close();
            if (other != null) {
                other.close();
            }
        }
    }

    /**
     * AC-6: of two instances with schedulers on, only the leader expires and closes orders, also when
     * both trigger end of day at the same moment. Each instance's own counters show who did the work.
     */
    @Test
    void schedulersRunOnTheLeaderOnly() throws Exception {
        // End of day runs for its nearest scheduled cutoff (SPEC-0093 F3), so the test fires it as the
        // cron would, near a cutoff: one scheduled CUTOFF_LEAD ahead in UTC, after the test is done.
        // At an arbitrary time of day the nearest cutoff can be yesterday's, which leaves orders
        // expired since then for the next end of day. A lead shorter than the test lets the cutoff
        // pass before the orders are due under load, and end of day then closes none (SPEC-0113).
        String cutoffSoon = java.time.LocalTime.now(ZoneOffset.UTC).plus(TestWindows.CUTOFF_LEAD)
                .format(java.time.format.DateTimeFormatter.ofPattern("H:mm"));
        Map<String, Object> schedulers = Map.of(
                "oms.end-of-day.enabled", "true",
                "oms.end-of-day.gtd-poll-interval-ms", "500",
                "oms.end-of-day.time", cutoffSoon,
                "oms.end-of-day.zone", "UTC");
        ConfigurableApplicationContext a = SecondInstance.startIsolated(environment, "sched", schedulers);
        ConfigurableApplicationContext b = SecondInstance.startIsolated(environment, "sched", schedulers);
        try {
            List<String> due = new ArrayList<>();
            // due within seconds: a GTD order needs a future expireTime at creation (SPEC-0089). Each is
            // due GTD_LEAD after its own creation, so a slow creation is never refused (SPEC-0113)
            for (int i = 0; i < 3; i++) {
                due.add(createGtd(a, Instant.now().plus(TestWindows.GTD_LEAD)));
            }
            OrderRepository orders = a.getBean(OrderRepository.class);
            Await.until("GTD expiry ran", TestWindows.PATIENT,
                    () -> due.stream().allMatch(id -> orders.findByOrderId(id).orElseThrow().getState() == State.EXP));
            // two more 500 ms GTD polls on both instances, watched: a follower must still do nothing
            Await.holdsFor("at most one instance holds the scheduler role and expires orders", TestWindows.QUIET,
                    () -> !(holdsScheduler(a) && holdsScheduler(b))
                            && (endOfDayOrders(a, "expire") == 0.0 || endOfDayOrders(b, "expire") == 0.0));

            CountDownLatch go = new CountDownLatch(1);
            CompletableFuture<Void> onA = CompletableFuture.runAsync(() -> invokeEndOfDay(a, go));
            CompletableFuture<Void> onB = CompletableFuture.runAsync(() -> invokeEndOfDay(b, go));
            go.countDown();
            CompletableFuture.allOf(onA, onB).get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS);

            boolean aLeads = holdsScheduler(a);
            assertTrue(aLeads != holdsScheduler(b), "exactly one scheduler leader");
            ConfigurableApplicationContext leader = aLeads ? a : b;
            ConfigurableApplicationContext follower = aLeads ? b : a;
            assertTrue(endOfDayOrders(leader, "expire") >= 3, "the leader expired the due orders");
            assertTrue(endOfDayOrders(leader, "close") >= 3, "the leader closed them");
            assertEquals(0.0, endOfDayOrders(follower, "expire"), "the follower expired nothing");
            assertEquals(0.0, endOfDayOrders(follower, "close"), "the follower closed nothing");

            OrderEventRepository events = a.getBean(OrderEventRepository.class);
            CommandLogRepository log = a.getBean(CommandLogRepository.class);
            for (String orderId : due) {
                List<OrderEvent> history = events.findByOrderIdOrderByVersionAsc(orderId);
                assertEquals(1, history.stream().filter(e -> e.getEvent() == Event.EXP).count(), orderId);
                assertEquals(1, history.stream().filter(e -> e.getEvent() == Event.CLOSE).count(), orderId);
                List<CommandLogEntry> scheduled = log.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                        .filter(e -> e.getPrincipal() != null && e.getPrincipal().startsWith("oms-core:"))
                        .toList();
                assertEquals(List.of("OrderExpireCmd", "OrderCloseCmd"), scheduled.stream().map(CommandLogEntry::getType).toList(),
                        "one expiry and one close, each run by one instance only: " + scheduled);
            }
        } finally {
            a.close();
            b.close();
        }
    }

    /**
     * SPEC-0049 AC-7: of two instances with the event-log reconciler scheduled, only the scheduler
     * leader samples; the follower's sampled-orders counter stays 0.
     */
    @Test
    void reconcilerRunsOnTheLeaderOnly() throws Exception {
        Map<String, Object> reconciling = Map.of(
                "oms.reconciliation.enabled", "true",
                "oms.reconciliation.interval-ms", "300",
                "oms.reconciliation.initial-delay-ms", "0");
        ConfigurableApplicationContext a = SecondInstance.startIsolated(environment, "recon", reconciling);
        ConfigurableApplicationContext b = SecondInstance.startIsolated(environment, "recon", reconciling);
        try {
            create(a);
            create(b);
            Await.until("the reconciler sampled on one instance", TestWindows.PATIENT, () -> sampled(a) + sampled(b) > 0);
            // three more 300 ms runs on both schedules, watched: only one instance samples
            Await.holdsFor("at most one instance samples", TestWindows.QUIET, () -> sampled(a) == 0 || sampled(b) == 0);

            boolean aLeads = holdsScheduler(a);
            assertTrue(aLeads != holdsScheduler(b), "exactly one scheduler leader");
            ConfigurableApplicationContext leader = aLeads ? a : b;
            ConfigurableApplicationContext follower = aLeads ? b : a;
            assertTrue(sampled(leader) > 0, "the leader reconciles");
            assertEquals(0.0, sampled(follower), "the follower samples nothing");
        } finally {
            a.close();
            b.close();
        }
    }

    private static double sampled(ConfigurableApplicationContext instance) {
        var counter = instance.getBean(MeterRegistry.class).find("oms.event_log.sampled").counter();
        return counter == null ? 0 : counter.count();
    }

    /**
     * AC-7: two instances take fills for the same orders at once: over Kafka (split between them by
     * partition) and directly on the other instance. Nothing is dead-lettered, every order adds up,
     * and each order's records reach each of the three outbound topics in version order.
     *
     * <p>SPEC-0047: pooled ids from two instances interleave, so an order's event ids need not follow
     * its versions. The test makes that happen on one order, {@code interleaved}, before the concurrent
     * phase (SPEC-0113 D9), so the ordering assertions below always cover an order whose ids are out of
     * version order.
     */
    @Test
    void contentionLeavesNothingDeadLettered() throws Exception {
        try (Consumer<Object, Object> ordersTopic = TestConsumers.atEnd(consumerFactory, "orders");
                Consumer<Object, Object> executionsTopic = TestConsumers.atEnd(consumerFactory, "oms_executions");
                Consumer<Object, Object> orderExecutionsTopic = TestConsumers.atEnd(consumerFactory, "oms_order_executions")) {
            contention(Map.of("orders", ordersTopic, "oms_executions", executionsTopic, "oms_order_executions", orderExecutionsTopic));
        }
    }

    private void contention(Map<String, Consumer<Object, Object>> topics) throws Exception {
        CommandDispatcher otherInstance = second.getBean(CommandDispatcher.class);
        String interleaved = interleavedOrder(otherInstance);
        String hot = createLiveOrderOf("ACC-HOT", "1000");
        List<String> spread = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            spread.add(createLiveOrderOf("ACC-SPREAD", "50"));
        }

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<CompletableFuture<?>> work = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                send(hot, fill(hot + "-K" + i, hot, "10"));
                String execId = hot + "-D" + i;
                work.add(CompletableFuture.runAsync(() -> {
                    CommandDispatch outcome = otherInstance.dispatch(fillCommand(hot, execId), CommandOrigin.rest(null, Instant.now()));
                    assertTrue(outcome instanceof CommandDispatch.Applied, "applied on the other instance: " + outcome);
                }, pool));
            }
            for (String orderId : spread) {
                for (int i = 0; i < 5; i++) {
                    send(orderId, fill(orderId + "-S" + i, orderId, "10"));
                }
            }
            for (CompletableFuture<?> each : work) {
                each.get(TestWindows.PATIENT.toMillis(), TimeUnit.MILLISECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        awaitUntil(() -> executionCount(hot) == 100 && spread.stream().allMatch(id -> executionCount(id) == 5),
                "every fill applied");
        assertEquals(0, new BigDecimal("1000").compareTo(orderRepository.findByOrderId(hot).orElseThrow().getCumQty()));
        for (String orderId : spread) {
            assertEquals(State.FILLED, state(orderId), orderId);
            assertEquals(0, new BigDecimal("50").compareTo(orderRepository.findByOrderId(orderId).orElseThrow().getCumQty()), orderId);
        }
        // The command topic's real dead-letter topic (SPEC-0113 D14), watched: nothing lands there.
        String dlt = deadLetters.topicFor(commandTopic);
        Await.holdsFor("nothing on " + dlt, TestWindows.QUIET, () -> deadLettered(dlt) == 0);

        List<String> all = new ArrayList<>(spread);
        all.add(hot);
        all.add(interleaved);
        Map<String, Integer> versionCount = new HashMap<>();
        Map<String, Integer> fillCount = new HashMap<>();
        for (String orderId : all) {
            versionCount.put(orderId, (int) orderRepository.findByOrderId(orderId).orElseThrow().getTxNr());
            fillCount.put(orderId, (int) executionCount(orderId));
        }

        Map<String, List<Object>> orderMessages = recordsByOrder(topics.get("orders"), "orders", versionCount);
        for (String orderId : all) {
            List<Long> expected = new ArrayList<>();
            for (long v = 1; v <= versionCount.get(orderId); v++) {
                expected.add(v);
            }
            assertEquals(expected, versionsOf(orderMessages.get(orderId)), "every version of " + orderId + " on orders, in order");
            // SPEC-0047 AC-8: each record read back through a pointer is the stored snapshot of its version.
            for (Object record : orderMessages.get(orderId)) {
                long version = ((OrderMessage) record).getEventId();
                var snapshot = org.example.oms.model.OrderSnapshots.decode(orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).get((int) version - 1));
                assertEquals(wire(orderMessageMapper.toOrderMessage(snapshot, version)), record, orderId + " v" + version);
            }
        }
        Map<String, List<Object>> executions = null;
        for (String topic : List.of("oms_executions", "oms_order_executions")) {
            Map<String, List<Object>> fills = recordsByOrder(topics.get(topic), topic, fillCount);
            if (topic.equals("oms_executions")) {
                executions = fills;
            }
            for (String orderId : all) {
                List<Long> versions = versionsOf(fills.get(orderId));
                assertEquals(fillCount.get(orderId), versions.size(), "one record per fill of " + orderId + " on " + topic);
                assertEquals(versions.stream().distinct().sorted().toList(), versions,
                        "the fills of " + orderId + " on " + topic + " in version order");
            }
        }
        for (String orderId : all) {
            var order = orderRepository.findByOrderId(orderId).orElseThrow();
            Map<Long, org.example.common.model.Execution> byVersion = new HashMap<>();
            executionRepository.findAll().stream()
                    .filter(e -> orderId.equals(e.getOrderId()))
                    .forEach(e -> byVersion.put(e.getOrderVersion(), e));
            for (Object record : executions.get(orderId)) {
                long version = ((org.example.common.model.msg.Execution) record).getOrderVersion();
                assertEquals(wire(executionMessageMapper.toExecutionMessage(byVersion.get(version), order, version)), record,
                        "the execution of " + orderId + " v" + version + " is the stored one");
            }
        }
    }

    /**
     * A live order whose event ids are out of version order, made so on purpose (SPEC-0113 D9). Each
     * instance draws event ids from its own pooled-lo block of {@code order_event_seq} (50 ids), and the
     * two blocks are disjoint, so fills applied alternately on this instance and the other one produce
     * a descending pair of ids within a few fills. Ids that keep rising across an alternation need the
     * writer to have moved to a new block above the other's, and in three fills each an instance moves
     * at most once; so six alternating fills (A, B, A, B, A, B) cannot all rise.
     */
    private String interleavedOrder(CommandDispatcher otherInstance) throws Exception {
        String interleaved = createLiveOrderOf("ACC-SPREAD", "50");
        for (int i = 0; i < 6 && !eventIdsOutOfVersionOrder(interleaved); i++) {
            CommandDispatcher by = i % 2 == 0 ? commandDispatcher : otherInstance;
            CommandDispatch outcome = by.dispatch(fillCommand(interleaved, interleaved + "-I" + i), CommandOrigin.rest(null, Instant.now()));
            assertTrue(outcome instanceof CommandDispatch.Applied, "interleaving fill " + i + " applied: " + outcome);
        }
        assertTrue(eventIdsOutOfVersionOrder(interleaved),
                "precondition: " + interleaved + "'s event ids are out of version order, "
                        + jdbc.queryForList("select version || ':' || id from order_events where order_id = ? order by version",
                                String.class, interleaved));
        return interleaved;
    }

    /** Records on the dead-letter topic {@code dlt}, from its beginning; 0 while it does not exist. */
    private static int deadLettered(String dlt) {
        try {
            return TestConsumers.count(dlt, record -> true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private boolean eventIdsOutOfVersionOrder(String orderId) {
        List<Long> ids = jdbc.queryForList("select id from order_events where order_id = ? order by version", Long.class, orderId);
        return !ids.equals(ids.stream().sorted().toList());
    }

    /** The record as a consumer receives it: Avro keeps timestamps to the millisecond. */
    private Object wire(org.apache.avro.specific.SpecificRecord record) {
        return payloadCodec.decode(record.getSchema().getFullName(), payloadCodec.encode(record));
    }

    private static List<Long> versionsOf(List<Object> records) {
        return records.stream().map(r -> version(r).getValue()).toList();
    }

    // --- helpers -------------------------------------------------------------------------------

    /** Creates a live order of the given quantity. */
    private String createLiveOrderOf(String account, String quantity) throws Exception {
        var order = new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-TWO").account(account).symbol("AAPL")
                .side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170")).orderQty(new BigDecimal(quantity))
                .timeInForce(TimeInForce.DAY);
        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), Instant.now());
        assertTrue(result.isSuccess(), result.getErrorMessage());
        String orderId = result.getOrderId();
        send(orderId, new org.example.common.model.msg.OrderAcceptCmd(TestCommands.header(), orderId));
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");
        return orderId;
    }

    private static ExecutionCreateCmd fillCommand(String orderId, String execId) {
        return new ExecutionCreateCmd().type("ExecutionCreateCmd").execution(new org.example.common.model.cmd.Execution().symbol("AAPL")
                .execId(execId).orderId(orderId).lastQty(new BigDecimal("10")).lastPx(new BigDecimal("170")).execType("F"));
    }

    private static String create(ConfigurableApplicationContext instance) {
        return create(instance, TimeInForce.DAY, null);
    }

    private static String createGtd(ConfigurableApplicationContext instance, Instant expireTime) {
        return create(instance, TimeInForce.GOOD_TILL_DATE, expireTime);
    }

    private static String create(ConfigurableApplicationContext instance, TimeInForce tif, Instant expireTime) {
        var order = new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-TWO").account("ACC-TWO").symbol("AAPL")
                .side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170")).orderQty(new BigDecimal("100"))
                .timeInForce(tif)
                .expireTime(expireTime == null ? null : OffsetDateTime.ofInstant(expireTime, ZoneOffset.UTC));
        CommandDispatch outcome = instance.getBean(CommandDispatcher.class)
                .dispatch(new OrderCreateCmd().type("OrderCreateCmd").order(order), CommandOrigin.rest(null, Instant.now()));
        assertTrue(outcome instanceof CommandDispatch.Applied, "created: " + outcome);
        return outcome.orderId();
    }

    private static boolean relayLeader(ConfigurableApplicationContext instance) {
        try {
            String body = MockMvcBuilders.webAppContextSetup((WebApplicationContext) instance).build()
                    .perform(get("/actuator/health/leadership"))
                    .andReturn().getResponse().getContentAsString();
            return Boolean.TRUE.equals(JsonPath.read(body, "$.components.instanceRoles.details.outboxRelay"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the instance's end-of-day job, as its schedule would, once {@code go} opens. */
    private static void invokeEndOfDay(ConfigurableApplicationContext instance, CountDownLatch go) {
        try {
            EndOfDayScheduler scheduler = instance.getBean(EndOfDayScheduler.class);
            var endOfDay = EndOfDayScheduler.class.getDeclaredMethod("endOfDay");
            endOfDay.setAccessible(true);
            go.await();
            endOfDay.invoke(scheduler);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean holdsScheduler(ConfigurableApplicationContext instance) {
        return Boolean.TRUE.equals(instance.getBean(Leadership.class).held().get(Role.SCHEDULER));
    }

    /** This instance's own count of orders expired or closed by end of day. */
    private static double endOfDayOrders(ConfigurableApplicationContext instance, String step) {
        var counter = instance.getBean(MeterRegistry.class).find("oms.end-of-day.orders").tag("step", step).counter();
        return counter == null ? 0 : counter.count();
    }

    /** Outbox batches this instance claimed. */
    private static double drains(ConfigurableApplicationContext instance) {
        var counter = instance.getBean(MeterRegistry.class).find("oms.outbox.drains").counter();
        return counter == null ? 0 : counter.count();
    }

    /** Waits until a record of the order is on the topic the consumer reads. */
    private static void awaitPublished(Consumer<Object, Object> consumer, String orderId) throws InterruptedException {
        TestConsumers.first(consumer, value -> version(value) != null && orderId.equals(version(value).getKey()),
                "a record of " + orderId + " published");
    }

    /**
     * Each order's records on the consumer's topic in arrival order, read until every order has at
     * least the expected number of records, then {@link TestWindows#SETTLE} longer so that a duplicate
     * shows up too (R1). A record's version is the order message's eventId or the execution's
     * orderVersion. The consumer was opened at the topic's end before the orders were created.
     */
    private static Map<String, List<Object>> recordsByOrder(Consumer<Object, Object> consumer, String topic,
            Map<String, Integer> expected) throws InterruptedException {
        Map<String, List<Object>> byOrder = new HashMap<>();
        expected.keySet().forEach(id -> byOrder.put(id, new ArrayList<>()));
        TestConsumers.collect(consumer, record -> {
            Map.Entry<String, Long> version = version(record.value());
            if (version != null && byOrder.containsKey(version.getKey())) {
                byOrder.get(version.getKey()).add(record.value());
            }
        }, () -> expected.entrySet().stream().allMatch(e -> byOrder.get(e.getKey()).size() >= e.getValue()),
                "every expected record on " + topic);
        return byOrder;
    }

    private static Map.Entry<String, Long> version(Object value) {
        return switch (value) {
            case OrderMessage message -> Map.entry(message.getOrderId(), message.getEventId());
            case org.example.common.model.msg.Execution execution -> Map.entry(execution.getOrderId(), execution.getOrderVersion());
            case org.example.common.model.msg.OrderExecution fill -> Map.entry(fill.getOrderId(), fill.getOrderVersion());
            case null, default -> null;
        };
    }
}
