package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.example.common.model.State;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.oms.model.Event;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.service.endofday.EndOfDayService;
import org.example.oms.service.endofday.OrderExpiryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * SPEC-0029 AC-4 and AC-5, SPEC-0089 AC-7: the expiry step expires every open order whose
 * expireTime has passed, whatever its time in force; end of day expires the orders due by its
 * cutoff, then closes every order finished before it. Both issue the same commands as a client
 * would, so each change is an event with a published message.
 *
 * <p>The scheduler itself is off in tests (config/application.yml); the services are called with
 * explicit instants. Orders that should already be due are created with a received time in the past
 * ({@link #DAYS_AGO}), since their expireTime is computed from it. GOOD_TILL_CANCEL can no longer be
 * created (SPEC-0093), so a legacy GTC order and an order without an expire time are made by JDBC.
 */
class EndOfDayIntegrationTest extends AbstractFillFlowIntegrationTest {

    @Autowired OrderExpiryService orderExpiryService;
    @Autowired EndOfDayService endOfDayService;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired org.example.oms.repository.CommandLogRepository commandLogRepository;
    @Autowired org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor orderLifecycleCommandProcessor;
    @Autowired org.springframework.kafka.core.ConsumerFactory<Object, Object> consumerFactory;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired org.springframework.context.ApplicationContext applicationContext;

    private static final Instant NOW = Instant.now();
    /** A DAY order received then expired at an end of day before today. */
    private static final Instant DAYS_AGO = NOW.minus(java.time.Duration.ofDays(3));
    /** The expire time of a GTD order received {@link #DAYS_AGO}: long passed. Whole seconds, as stored. */
    private static final Instant GTD_PASSED = DAYS_AGO.plus(java.time.Duration.ofHours(1))
            .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);

    // SPEC-0093 AC-1: an open order without an expire time is due at once.
    @Test
    void pollExpiresOpenOrderWithoutExpireTime() {
        String day = live(order(TimeInForce.DAY, null));
        jdbc.update("update orders set expire_time = null where order_id = ?", day);

        orderExpiryService.expireDue(Instant.now());

        assertEquals(State.EXP, state(day));
        assertEquals(Event.EXP, lastEvent(day));
        assertEquals("DAY order expired: no expire time", expiryText(day));
    }

    // SPEC-0093 AC-2: nothing writes expire times at start-up; a finished order keeps its null.
    @Test
    void startupHasNoExpireTimeWriter() throws Exception {
        java.util.List<Object> startupRunners = new java.util.ArrayList<>();
        startupRunners.addAll(applicationContext.getBeansOfType(org.springframework.boot.ApplicationRunner.class).values());
        startupRunners.addAll(applicationContext.getBeansOfType(org.springframework.boot.CommandLineRunner.class).values());
        for (Object runner : startupRunners) {
            String type = org.springframework.aop.support.AopUtils.getTargetClass(runner).getName();
            // ReplicaSchema migrates the archive replica's schema (SPEC-0052); it writes no order.
            assertTrue(!type.startsWith("org.example.oms.") || type.equals("org.example.oms.archive.ReplicaSchema"),
                    type + " runs at start-up");
        }
        org.junit.jupiter.api.Assertions.assertThrows(ClassNotFoundException.class,
                () -> Class.forName("org.example.oms.service.endofday.ExpireTimeBackfill"));

        String filled = live(laterGtd());
        assertEquals(201, postFill(filled + "-F1", filled, "100", null));
        jdbc.update("update orders set expire_time = null where order_id = ?", filled);
        orderExpiryService.expireDue(Instant.now());
        Thread.sleep(20);
        endOfDayService.run(Instant.now());

        assertEquals(State.CLOSED, state(filled));
        assertEquals(null, jdbc.queryForObject("select expire_time from orders where order_id = ?",
                java.sql.Timestamp.class, filled), "no expire time is written");
    }

    // SPEC-0093 AC-3: end of day at its cutoff expires the orders due exactly then.
    @Test
    void endOfDayAtTheCutoffExpiresOrdersDueThen() {
        Instant cutoff = Instant.now().plusSeconds(60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        String due = live(order(TimeInForce.GOOD_TILL_DATE, cutoff));

        endOfDayService.run(cutoff);

        assertTrue(orderEventRepository.findByOrderIdOrderByVersionAsc(due).stream().anyMatch(e -> e.getEvent() == Event.EXP),
                "expired by the end of day at its expire time");
        String day = java.time.format.DateTimeFormatter.BASIC_ISO_DATE.withZone(ZoneOffset.UTC).format(cutoff);
        assertEquals("EXP-" + due + "-" + day, scheduled(due, "OrderExpireCmd").getCommandId());
        assertEquals("EOD-" + due + "-" + day, scheduled(due, "OrderCloseCmd").getCommandId(),
                "expired by the cutoff: closed by the same end of day");
    }

    // SPEC-0093 AC-5: an open GTC order left from before is expired by the poll, however far its expire time.
    @Test
    void pollExpiresOpenGoodTillCancelOrders() {
        String gtc = live(order(TimeInForce.GOOD_TILL_DATE, NOW.plus(java.time.Duration.ofDays(365))));
        jdbc.update("update orders set time_in_force = 'GOOD_TILL_CANCEL' where order_id = ?", gtc);

        orderExpiryService.expireDue(Instant.now());

        assertEquals(State.EXP, state(gtc));
        assertEquals("GOOD_TILL_CANCEL order expired: time in force no longer supported", expiryText(gtc));
    }

    // SPEC-0093 AC-9: the expiry text says why.
    @Test
    void expiryTextSaysWhy() {
        String gtd = live(dueGtd());
        orderExpiryService.expireDue(Instant.now());
        assertEquals("GOOD_TILL_DATE order expired: expire time " + GTD_PASSED + " reached", expiryText(gtd));

        String day = live(order(TimeInForce.DAY, null, DAYS_AGO));
        String noTif = live(order(null, null, DAYS_AGO));
        endOfDayService.run(Instant.now());
        assertEquals("DAY order expired at end of day", expiryText(day));
        assertEquals("DAY order expired at end of day", expiryText(noTif), "no time in force is DAY");
    }

    // SPEC-0094 AC-1: the poll's expiry reason is a notice on the order, in the query API and published.
    @Test
    void pollExpiryWritesNotice() throws Exception {
        String gtd = live(dueGtd());
        orderExpiryService.expireDue(Instant.now());

        String reason = expiryText(gtd);
        org.example.common.model.Order persisted = orderRepository.findByOrderId(gtd).orElseThrow();
        assertEquals(1, persisted.getNotices().size(), "one notice: " + persisted.getNotices());
        org.example.common.model.OrderNotice notice = persisted.getNotices().get(0);
        assertEquals("EXPIRY", notice.type());
        assertEquals(org.example.common.model.NoticeSeverity.INFO, notice.severity());
        assertEquals(reason, notice.text());
        assertTrue(notice.time() != null, "recorded with a time");
        assertEquals(null, persisted.getText(), "the client's text is untouched");

        mockMvc().perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/query/orders/" + gtd))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.notices.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.notices[0].type").value("EXPIRY"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.notices[0].severity").value("INFO"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.notices[0].text").value(reason))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.notices[0].time").isNotEmpty());

        long expVersion = versionOf(gtd, Event.EXP);
        org.example.common.model.msg.OrderMessage published = published(gtd, expVersion);
        assertEquals(1, published.getNotices().size());
        assertEquals("EXPIRY", published.getNotices().get(0).getType());
        assertEquals(org.example.common.model.msg.NoticeSeverity.INFO, published.getNotices().get(0).getSeverity());
        assertEquals(reason, published.getNotices().get(0).getText());
        assertTrue(published.getNotices().get(0).getTime() != null, "published with a time");
    }

    // SPEC-0094 AC-2: end of day's expiry, and one without an expire time, say so in the notice.
    @Test
    void endOfDayExpiryWritesNotice() {
        String day = live(order(TimeInForce.DAY, null, DAYS_AGO));
        endOfDayService.run(Instant.now());
        org.example.common.model.OrderNotice dayNotice = onlyNotice(day);
        assertEquals("EXPIRY", dayNotice.type());
        assertEquals(org.example.common.model.NoticeSeverity.INFO, dayNotice.severity());
        assertEquals("DAY order expired at end of day", dayNotice.text());

        String noExpireTime = live(order(TimeInForce.DAY, null));
        jdbc.update("update orders set expire_time = null where order_id = ?", noExpireTime);
        endOfDayService.run(Instant.now());
        assertEquals("DAY order expired: no expire time", onlyNotice(noExpireTime).text());
    }

    private org.example.common.model.OrderNotice onlyNotice(String orderId) {
        var notices = orderRepository.findByOrderId(orderId).orElseThrow().getNotices();
        assertEquals(1, notices == null ? 0 : notices.size(), "one notice on " + orderId + ": " + notices);
        return notices.get(0);
    }

    /** The order's message published for the event of that version. */
    private org.example.common.model.msg.OrderMessage published(String orderId, long version) {
        java.util.Properties fromStart = TestCommands.avroValues();
        fromStart.put(org.apache.kafka.clients.consumer.ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (var consumer = consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, fromStart)) {
            consumer.subscribe(java.util.List.of("orders"));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : consumer.poll(java.time.Duration.ofMillis(200))) {
                    if (record.value() instanceof org.example.common.model.msg.OrderMessage message
                            && orderId.equals(message.getOrderId())
                            && Long.valueOf(version).equals(message.getEventId())) {
                        return message;
                    }
                }
            }
        }
        throw new AssertionError("no OrderMessage v" + version + " of " + orderId + " published");
    }

    /** The text of the order's expiry: its EXP event's command. */
    private String expiryText(String orderId) {
        var exp = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).stream()
                .filter(e -> e.getEvent() == Event.EXP).findFirst()
                .orElseThrow(() -> new AssertionError("EXP of " + orderId + " not recorded"));
        return ((org.example.common.model.cmd.OrderExpireCmd) exp.getTransaction()).getText();
    }

    /** A GTD order received {@link #DAYS_AGO} whose expire time has long passed. */
    private String dueGtd() {
        return order(TimeInForce.GOOD_TILL_DATE, GTD_PASSED, DAYS_AGO);
    }

    /** A GTD order received now that is not due for ten days. */
    private String laterGtd() {
        return order(TimeInForce.GOOD_TILL_DATE, NOW.plus(java.time.Duration.ofDays(10)));
    }

    // SPEC-0089 AC-7
    @Test
    void expiryPollExpiresEveryTimeInForceOnceDue() throws Exception {
        Instant due = NOW.plusSeconds(120);
        String gtdLive = live(order(TimeInForce.GOOD_TILL_DATE, NOW.plusSeconds(60)));
        String gtdUnack = order(TimeInForce.GOOD_TILL_DATE, NOW.plusSeconds(60));
        String gtdPast = live(dueGtd());
        String atTheClose = live(order(TimeInForce.AT_THE_CLOSE, null, DAYS_AGO));
        String dayUnack = order(TimeInForce.DAY, null, DAYS_AGO);
        String gtdNotYetDue = live(order(TimeInForce.GOOD_TILL_DATE, NOW.plus(java.time.Duration.ofDays(10))));
        String filled = live(dueGtd());
        assertEquals(201, postFill(filled + "-F1", filled, "100", null));

        orderExpiryService.expireDue(due);

        for (String expired : java.util.List.of(gtdLive, gtdUnack, gtdPast, atTheClose, dayUnack)) {
            assertEquals(State.EXP, state(expired), expired);
            assertEquals(Event.EXP, lastEvent(expired), expired);
        }
        assertTrue(publishedInState(gtdPast, org.example.common.model.msg.State.EXP), "the expiry is published on orders");
        assertEquals(State.LIVE, state(gtdNotYetDue));
        assertEquals(State.FILLED, state(filled), "a finished order is not expired");

        long gtdEvents = events(gtdPast);
        orderExpiryService.expireDue(due);
        assertEquals(gtdEvents, events(gtdPast), "a second run the same day adds no EXP event");
    }

    // SPEC-0089 design D5: the poll expiring a DAY order just after the cutoff does not delay its close.
    @Test
    void endOfDayClosesOrdersThePollExpiredAfterCutoff() throws Exception {
        String day = live(order(TimeInForce.DAY, null, DAYS_AGO));
        Instant cutoff = Instant.now();
        Thread.sleep(20);
        orderExpiryService.expireDue(Instant.now());
        assertEquals(State.EXP, state(day));

        endOfDayService.run(cutoff);

        assertEquals(State.CLOSED, state(day), "expired by the cutoff: closed by that end of day");
    }

    // AC-4
    @Test
    void endOfDayExpiresDayOrders() {
        String dayLive = live(order(TimeInForce.DAY, null, DAYS_AGO));
        String dayUnack = order(TimeInForce.DAY, null, DAYS_AGO);
        String gtd = live(laterGtd());
        // No time in force: DAY, the FIX default (review).
        String noTif = live(order(null, null, DAYS_AGO));

        endOfDayService.run(Instant.now());

        assertEquals(State.CLOSED, state(dayLive), "expired, then closed by the same end of day");
        assertEquals(State.CLOSED, state(dayUnack));
        assertTrue(orderEventRepository.findByOrderIdOrderByVersionAsc(dayLive).stream().anyMatch(e -> e.getEvent() == Event.EXP),
                "the expiry is recorded before the close");
        assertEquals(State.LIVE, state(gtd), "a good till date order not yet due survives the day");
        assertEquals(State.CLOSED, state(noTif), "no time in force means DAY");
    }

    // AC-5
    @Test
    void endOfDayClosesOrdersFinishedBeforeTheCutoff() throws Exception {
        String filled = live(laterGtd());
        assertEquals(201, postFill(filled + "-F1", filled, "100", null));
        String expired = live(dueGtd());
        orderExpiryService.expireDue(NOW);
        assertEquals(State.EXP, state(expired));
        String cancelled = live(laterGtd());
        assertTrue(orderLifecycleCommandProcessor.process(
                new org.example.common.model.cmd.OrderCancelCmd().type("OrderCancelCmd").commandId(java.util.UUID.randomUUID().toString()).orderId(cancelled), Instant.now()).isSuccess());
        String rejected = laterGtd();
        assertTrue(orderLifecycleCommandProcessor.process(
                new org.example.common.model.cmd.OrderRejectCmd().type("OrderRejectCmd").commandId(java.util.UUID.randomUUID().toString()).orderId(rejected), Instant.now()).isSuccess());

        Thread.sleep(20);
        Instant cutoff = Instant.now();
        Thread.sleep(20);
        String filledAfterCutoff = live(laterGtd());
        assertEquals(201, postFill(filledAfterCutoff + "-F1", filledAfterCutoff, "100", null));

        endOfDayService.run(cutoff);

        for (String finished : java.util.List.of(filled, expired, cancelled, rejected)) {
            assertEquals(State.CLOSED, state(finished), finished);
            assertEquals(Event.CLOSE, lastEvent(finished), finished);
        }
        assertTrue(publishedInState(filled, org.example.common.model.msg.State.CLOSED), "the close is published on orders");
        assertEquals(0, new BigDecimal("100").compareTo(orderRepository.findByOrderId(filled).orElseThrow().getCumQty()));
        assertEquals(State.FILLED, state(filledAfterCutoff), "finished after the cutoff: closed by the next end of day");
    }

    /** SPEC-0046 AC-5: the scheduled jobs' commands are logged with the scheduler as their sender. */
    @Test
    void scheduledCommandsAreLoggedAsScheduler() throws Exception {
        String filled = live(laterGtd());
        assertEquals(201, postFill(filled + "-F1", filled, "100", null));
        String due = live(dueGtd());
        orderExpiryService.expireDue(NOW);
        Thread.sleep(20);

        endOfDayService.run(Instant.now());

        org.example.oms.model.CommandLogEntry close = scheduled(filled, "OrderCloseCmd");
        assertEquals(org.example.oms.model.CommandSource.SCHEDULER, close.getSource());
        assertEquals("oms-core:end-of-day", close.getPrincipal());
        assertEquals(org.example.oms.model.CommandOutcome.APPLIED, close.getOutcome());
        assertEquals(versionOf(filled, Event.CLOSE), close.getEventVersion(), "the CLOSE event's version");
        org.example.oms.model.CommandLogEntry expiry = scheduled(due, "OrderExpireCmd");
        assertEquals(org.example.oms.model.CommandSource.SCHEDULER, expiry.getSource());
        assertEquals("oms-core:expiry", expiry.getPrincipal());
        assertEquals(org.example.oms.model.CommandOutcome.APPLIED, expiry.getOutcome());
        assertEquals(versionOf(due, Event.EXP), expiry.getEventVersion(), "the EXP event's version");
    }

    private long versionOf(String orderId, Event event) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).stream()
                .filter(e -> e.getEvent() == event)
                .findFirst()
                .orElseThrow(() -> new AssertionError(event + " of " + orderId + " not recorded"))
                .getVersion();
    }

    private org.example.oms.model.CommandLogEntry scheduled(String orderId, String type) {
        return commandLogRepository.findByOrderIdOrderByReceivedAtAscIdAsc(orderId).stream()
                .filter(e -> type.equals(e.getType()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(type + " of " + orderId + " not logged"));
    }

    // AC-4, AC-5
    @Test
    void stepsAreIdempotent() {
        String due = live(dueGtd());
        String day = live(order(TimeInForce.DAY, null, DAYS_AGO));
        orderExpiryService.expireDue(NOW);
        endOfDayService.run(Instant.now());
        long dueEvents = events(due);
        long dayEvents = events(day);

        orderExpiryService.expireDue(NOW);
        endOfDayService.run(Instant.now());

        assertEquals(State.CLOSED, state(due));
        assertEquals(State.CLOSED, state(day));
        assertEquals(dueEvents, events(due), "nothing more for an order already closed");
        assertEquals(dayEvents, events(day));
    }

    // ----------------------------------------------------------------------------------------

    /** Creates an UNACK order with the given time in force, received now. */
    private String order(TimeInForce timeInForce, Instant expireTime) {
        return order(timeInForce, expireTime, Instant.now());
    }

    /** Creates an UNACK order with the given time in force, received at {@code receivedTime}. */
    private String order(TimeInForce timeInForce, Instant expireTime, Instant receivedTime) {
        var order = new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID())
                .sessionId("SES-EOD")
                .account("ACC-EOD")
                .symbol("AAPL")
                .side(Side.BUY)
                .ordType(OrdType.LIMIT)
                .price(new BigDecimal("170"))
                .orderQty(new BigDecimal("100"))
                .timeInForce(timeInForce)
                .expireTime(expireTime == null ? null : OffsetDateTime.ofInstant(expireTime, ZoneOffset.UTC));
        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), receivedTime);
        assertTrue(result.isSuccess(), result.getErrorMessage());
        return result.getOrderId();
    }

    private String live(String orderId) {
        var accepted = orderLifecycleCommandProcessor.process(
                new OrderAcceptCmd().orderId(orderId).type("OrderAcceptCmd"), Instant.now());
        assertTrue(accepted.isSuccess(), accepted.getErrorMessage());
        return orderId;
    }

    private boolean publishedInState(String orderId, org.example.common.model.msg.State state) {
        java.util.Properties fromStart = TestCommands.avroValues();
        fromStart.put(org.apache.kafka.clients.consumer.ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (var consumer = consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, fromStart)) {
            consumer.subscribe(java.util.List.of("orders"));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : consumer.poll(java.time.Duration.ofMillis(200))) {
                    if (record.value() instanceof org.example.common.model.msg.OrderMessage message
                            && orderId.equals(message.getOrderId())
                            && message.getState() == state) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private Event lastEvent(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).getLast().getEvent();
    }

    private long events(String orderId) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).size();
    }

}
