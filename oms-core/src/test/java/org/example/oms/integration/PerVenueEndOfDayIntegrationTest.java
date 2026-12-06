package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.example.common.model.State;
import org.example.common.model.cmd.OrderAcceptCmd;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.service.endofday.EndOfDayService;
import org.example.oms.service.lifecycle.OrderLifecycleCommandProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.test.context.TestPropertySource;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0104 AC-4: each venue's end of day expires and closes only that venue's orders, with EXP /
 * CLOSE events and published OrderMessages, counted with the venue; the other venue's orders are left
 * for its own end of day.
 *
 * <p>The calendars are those of {@link TradingCalendarIntegrationTest} (same properties, one context):
 * XNAS the default venue, XSWX a second venue in Zurich.
 */
@TestPropertySource(properties = {
        "oms.trading-calendar.default-venue=XNAS",
        "oms.trading-calendar.venues.XNAS.zone=America/New_York",
        "oms.trading-calendar.venues.XNAS.end-of-day-time=17:00",
        "oms.trading-calendar.venues.XNAS.holidays[0]=2026-12-25",
        "oms.trading-calendar.venues.XNAS.early-closes[0].date=2026-11-27",
        "oms.trading-calendar.venues.XNAS.early-closes[0].time=14:00",
        "oms.trading-calendar.venues.XSWX.zone=Europe/Zurich",
        "oms.trading-calendar.venues.XSWX.end-of-day-time=17:30"})
class PerVenueEndOfDayIntegrationTest extends AbstractFillFlowIntegrationTest {

    /** Received a week ago: a DAY order's session has ended, whatever the weekday, at either venue. */
    private static final Instant WEEK_AGO = Instant.now().minus(Duration.ofDays(7));

    @Autowired EndOfDayService endOfDayService;
    @Autowired OrderLifecycleCommandProcessor orderLifecycleCommandProcessor;
    @Autowired OrderEventRepository orderEventRepository;
    @Autowired ConsumerFactory<Object, Object> consumerFactory;
    @Autowired MeterRegistry meterRegistry;

    @Test
    void eachVenuesEndOfDayTouchesOnlyItsOrders() throws Exception {
        String swxDay = live(create("XSWX", WEEK_AGO));
        String swxFilled = filled(live(create("XSWX", Instant.now())));
        String nasDay = live(create("XNAS", WEEK_AGO));
        String nasFilled = filled(live(create("XNAS", Instant.now())));
        Thread.sleep(20);
        Instant cutoff = Instant.now();
        double expiredBefore = count("expire", "XSWX");
        double closedBefore = count("close", "XSWX");
        Map<String, Long> nasEventsBefore = eventCounts(nasDay, nasFilled);

        endOfDayService.run("XSWX", cutoff);

        assertEquals(State.CLOSED, state(swxDay), "expired, then closed by XSWX's end of day");
        assertEquals(State.CLOSED, state(swxFilled));
        assertTrue(hasEvents(swxDay, Event.EXP, Event.CLOSE), "EXP and CLOSE of " + swxDay);
        assertTrue(hasEvents(swxFilled, Event.CLOSE), "CLOSE of " + swxFilled);
        assertTrue(publishedInState(swxDay, org.example.common.model.msg.State.EXP), "EXP of " + swxDay + " published");
        assertTrue(publishedInState(swxDay, org.example.common.model.msg.State.CLOSED), "CLOSED of " + swxDay + " published");
        assertTrue(publishedInState(swxFilled, org.example.common.model.msg.State.CLOSED), "CLOSED of " + swxFilled + " published");
        assertEquals(expiredBefore + 1, count("expire", "XSWX"));
        assertEquals(closedBefore + 2, count("close", "XSWX"));

        assertEquals(State.LIVE, state(nasDay), "XNAS orders untouched by XSWX's end of day");
        assertEquals(State.FILLED, state(nasFilled));
        assertEquals(nasEventsBefore, eventCounts(nasDay, nasFilled), "no event on the XNAS orders");

        String swxStillOpen = live(create("XSWX", WEEK_AGO)); // due, but not XNAS's
        long swxStillOpenEvents = orderEventRepository.findByOrderIdOrderByVersionAsc(swxStillOpen).size();

        endOfDayService.run(cutoff); // the default venue, XNAS

        assertEquals(State.CLOSED, state(nasDay));
        assertEquals(State.CLOSED, state(nasFilled));
        assertTrue(hasEvents(nasDay, Event.EXP, Event.CLOSE));
        assertTrue(publishedInState(nasFilled, org.example.common.model.msg.State.CLOSED));
        assertEquals(State.LIVE, state(swxStillOpen), "the default venue's end of day leaves XSWX orders alone");
        assertEquals(swxStillOpenEvents, orderEventRepository.findByOrderIdOrderByVersionAsc(swxStillOpen).size());
    }

    private double count(String step, String venue) {
        var counter = meterRegistry.find("oms.end-of-day.orders").tag("step", step).tag("venue", venue).counter();
        return counter == null ? 0 : counter.count();
    }

    private String create(String venue, Instant receivedAt) {
        var order = TradingCalendarIntegrationTest.dayOrder(venue, null).sessionId("SES-VENUE-EOD");
        var result = orderCreateCommandProcessor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), receivedAt);
        assertTrue(result.isSuccess(), result.getErrorMessage());
        return result.getOrderId();
    }

    private String live(String orderId) {
        var accepted = orderLifecycleCommandProcessor.process(new OrderAcceptCmd().orderId(orderId).type("OrderAcceptCmd"), Instant.now());
        assertTrue(accepted.isSuccess(), accepted.getErrorMessage());
        return orderId;
    }

    private String filled(String orderId) throws Exception {
        assertEquals(201, postFill(orderId + "-F1", orderId, "100", null));
        assertEquals(State.FILLED, state(orderId));
        return orderId;
    }

    private boolean hasEvents(String orderId, Event... events) {
        List<Event> recorded = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).stream().map(OrderEvent::getEvent).toList();
        return recorded.containsAll(List.of(events));
    }

    private Map<String, Long> eventCounts(String... orderIds) {
        return java.util.Arrays.stream(orderIds).collect(Collectors.toMap(id -> id,
                id -> (long) orderEventRepository.findByOrderIdOrderByVersionAsc(id).size()));
    }

    private boolean publishedInState(String orderId, org.example.common.model.msg.State state) {
        java.util.Properties fromStart = TestCommands.avroValues();
        fromStart.put(org.apache.kafka.clients.consumer.ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (var consumer = consumerFactory.createConsumer("it-" + UUID.randomUUID(), null, null, fromStart)) {
            consumer.subscribe(List.of("orders"));
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : consumer.poll(Duration.ofMillis(200))) {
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
}
