package org.example.oms.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.example.common.model.State;
import org.example.common.model.cmd.OrdType;
import org.example.common.model.cmd.OrderCreateCmd;
import org.example.common.model.cmd.Side;
import org.example.common.model.cmd.TimeInForce;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.service.command.OrderCreateCommandProcessor;
import org.example.oms.service.endofday.OrderExpiryService;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;

import com.jayway.jsonpath.JsonPath;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0104 AC-1, AC-2, AC-3, AC-6: a DAY order's expireTime is the end of its venue's next trading
 * session — skipping weekends and holidays, honouring early closes, per venue — in the database, the
 * query API and the NEW_ORDER event's snapshot; a stored expireTime survives a calendar change.
 *
 * <p>The calendars are test-configured (the same properties as {@link PerVenueEndOfDayIntegrationTest},
 * so both share one context): XNAS (default, 17:00 New York, weekends off, holiday 2026-12-25, early
 * close 14:00 on 2026-11-27) and XSWX (17:30 Zurich, weekends off).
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
class TradingCalendarIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final ZoneId NY = ZoneId.of("America/New_York");
    private static final ZoneId ZURICH = ZoneId.of("Europe/Zurich");

    @Autowired OrderEventRepository orderEventRepository;
    @Autowired OrderSnapshotCodec snapshotCodec;
    @Autowired OrderExpiryService orderExpiryService;
    @Autowired MeterRegistry meterRegistry;
    @Autowired Environment environment;

    private static Instant at(String localDateTime, ZoneId zone) {
        return LocalDateTime.parse(localDateTime).atZone(zone).toInstant();
    }

    static org.example.common.model.cmd.Order dayOrder(String exDestination, String securityExchange) {
        return new org.example.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID())
                .sessionId("SES-CAL")
                .account("ACC-EXP")
                .symbol("AAPL")
                .side(Side.BUY)
                .ordType(OrdType.LIMIT)
                .price(new BigDecimal("170"))
                .orderQty(new BigDecimal("100"))
                .timeInForce(TimeInForce.DAY)
                .exDestination(exDestination)
                .securityExchange(securityExchange);
    }

    private static String create(OrderCreateCommandProcessor processor, org.example.common.model.cmd.Order order, Instant receivedAt) {
        var result = processor.process(new OrderCreateCmd().type("OrderCreateCmd").order(order), receivedAt);
        assertTrue(result.isSuccess(), result.getErrorMessage());
        return result.getOrderId();
    }

    private String create(org.example.common.model.cmd.Order order, Instant receivedAt) {
        return create(orderCreateCommandProcessor, order, receivedAt);
    }

    /** The expireTime as the database, the query API and the NEW_ORDER snapshot hold it; all must agree. */
    private Instant expireTime(String orderId) throws Exception {
        Instant persisted = orderRepository.findByOrderId(orderId).orElseThrow().getExpireTime();

        String body = mockMvc().perform(get("/api/query/orders/" + orderId)).andReturn().getResponse().getContentAsString();
        Instant queried = OffsetDateTime.parse(JsonPath.read(body, "$.expireTime")).toInstant();

        OrderEvent created = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).stream()
                .filter(e -> e.getEvent() == Event.NEW_ORDER).findFirst().orElseThrow();
        Instant inSnapshot = snapshotCodec.decode(created).getExpireTime();

        assertEquals(persisted, queried, "query API of " + orderId);
        assertEquals(persisted, inSnapshot, "NEW_ORDER snapshot of " + orderId);
        return persisted;
    }

    // AC-1
    @Test
    void dayOrderExpiresAtTheNextTradingSessionEnd() throws Exception {
        String morning = create(dayOrder("XNAS", null), at("2026-12-24T10:00", NY));
        String evening = create(dayOrder("XNAS", null), at("2026-12-24T17:30", NY));
        String saturday = create(dayOrder("XNAS", null), at("2026-12-26T11:00", NY));

        assertEquals(at("2026-12-24T17:00", NY), expireTime(morning));
        assertEquals(at("2026-12-28T17:00", NY), expireTime(evening), "holiday Friday and the weekend skipped");
        assertEquals(at("2026-12-28T17:00", NY), expireTime(saturday));
    }

    // AC-2
    @Test
    void earlyCloseSetsTheExpireTime() throws Exception {
        String before = create(dayOrder("XNAS", null), at("2026-11-27T10:00", NY));
        String after = create(dayOrder("XNAS", null), at("2026-11-27T15:00", NY));

        assertEquals(at("2026-11-27T14:00", NY), expireTime(before));
        assertEquals(at("2026-11-30T17:00", NY), expireTime(after));
    }

    // AC-3
    @Test
    void venueDecidesTheCutoff() throws Exception {
        Instant received = at("2026-12-02T10:00", NY); // 16:00 in Zurich, before both cutoffs
        double unknownBefore = unknownVenueCount("XLON");

        String exDestination = create(dayOrder("XSWX", null), received);
        String securityExchange = create(dayOrder(null, "XSWX"), received);
        String none = create(dayOrder(null, null), received);
        String unknown = create(dayOrder("XLON", null), received);

        assertEquals(at("2026-12-02T17:30", ZURICH), expireTime(exDestination), "(a) exDestination XSWX");
        assertEquals(at("2026-12-02T17:30", ZURICH), expireTime(securityExchange), "(b) securityExchange XSWX");
        assertEquals(at("2026-12-02T17:00", NY), expireTime(none), "(c) no venue: the default");
        assertEquals(at("2026-12-02T17:00", NY), expireTime(unknown), "(d) unconfigured venue: the default");
        assertEquals(unknownBefore + 1, unknownVenueCount("XLON"), "(d) counted as an unknown venue");
    }

    private double unknownVenueCount(String venue) {
        var counter = meterRegistry.find("oms.trading-calendar.unknown-venue").tag("venue", venue).counter();
        return counter == null ? 0 : counter.count();
    }

    /**
     * AC-6: an instance without the 2026-12-25 holiday (a second instance, every-day calendar) creates
     * a DAY order expiring 2026-12-25 17:00 New York; this instance, whose calendar has the holiday,
     * reads the same expireTime, and its expiry poll expires the order once that instant has passed. A
     * GTD order whose client expireTime falls on a holiday keeps it.
     */
    @Test
    void storedExpireTimeSurvivesACalendarChange() throws Exception {
        LocalDate gtdHoliday = LocalDate.now(NY).plusDays(40);
        if (gtdHoliday.equals(LocalDate.of(2026, 12, 25))) {
            gtdHoliday = gtdHoliday.plusDays(1);
        }
        Map<String, Object> withoutChristmas = new HashMap<>();
        withoutChristmas.put("oms.trading-calendar.default-venue", "XNAS");
        withoutChristmas.put("oms.trading-calendar.venues.XNAS.zone", "America/New_York");
        withoutChristmas.put("oms.trading-calendar.venues.XNAS.end-of-day-time", "17:00");
        withoutChristmas.put("oms.trading-calendar.venues.XNAS.non-trading-days", "");
        withoutChristmas.put("oms.trading-calendar.venues.XNAS.holidays[0]", gtdHoliday.toString());

        String day;
        String gtd;
        Instant gtdExpireTime = gtdHoliday.atTime(12, 0).atZone(NY).toInstant();
        try (ConfigurableApplicationContext before = SecondInstance.start(environment, withoutChristmas)) {
            OrderCreateCommandProcessor processor = before.getBean(OrderCreateCommandProcessor.class);
            day = create(processor, dayOrder("XNAS", null), at("2026-12-25T10:00", NY));
            gtd = create(processor, dayOrder("XNAS", null).timeInForce(TimeInForce.GOOD_TILL_DATE)
                    .expireTime(OffsetDateTime.ofInstant(gtdExpireTime, ZoneOffset.UTC)), Instant.now());
        }
        Instant expireTime = at("2026-12-25T17:00", NY);
        assertEquals(expireTime, expireTime(day), "computed without the holiday");
        assertEquals(gtdExpireTime, expireTime(gtd), "GTD keeps the client's expireTime, on a holiday");

        // This instance has 2026-12-25 as a holiday: the stored expireTime stands.
        orderExpiryService.expireDue(expireTime.minusSeconds(1));
        assertTrue(state(day) == State.UNACK || state(day) == State.LIVE, "not yet due: " + state(day));
        assertEquals(expireTime, expireTime(day), "not recomputed");

        orderExpiryService.expireDue(expireTime.plusSeconds(1));
        assertEquals(State.EXP, state(day));
        assertTrue(orderEventRepository.findByOrderIdOrderByVersionAsc(day).stream().anyMatch(e -> e.getEvent() == Event.EXP));
        assertEquals(gtdExpireTime, expireTime(gtd));
    }
}
