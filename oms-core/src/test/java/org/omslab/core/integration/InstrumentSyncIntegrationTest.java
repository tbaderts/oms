package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.marketdata.Instrument;
import org.omslab.common.model.marketdata.InstrumentListing;
import org.omslab.core.service.instrument.InstrumentListingClient;
import org.omslab.core.service.instrument.InstrumentListingUnavailableException;
import org.omslab.core.service.instrument.InstrumentSync;
import org.omslab.core.service.instrument.InstrumentSync.Outcome;
import org.omslab.core.service.leadership.Leadership;
import org.omslab.core.service.leadership.Role;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * SPEC-0182 AC-2 to AC-8 and AC-10: what a listing does to the instrument table, and so to new orders
 * and the query API. A database of its own, because each test starts from twenty listed instruments
 * (F and S1 to S19) and BTCUSD instead of the migrated ones.
 */
class InstrumentSyncIntegrationTest extends AbstractKafkaPostgresIntegrationTest {

    private static final Instant DOWNLOADED = Instant.parse("2026-12-28T06:00:00Z");

    @DynamicPropertySource
    static void world(DynamicPropertyRegistry registry) {
        isolate("instrument_sync", "commands-instrument-sync");
        registry.add("spring.kafka.consumer.group-id", () -> "oms-instrument-sync");
    }

    @Autowired WebApplicationContext webApplicationContext;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired Leadership leadership;

    /** What the price service answers: a listing, none yet, or an exception. */
    private static final class StubClient extends InstrumentListingClient {
        private InstrumentListing listing;
        private boolean unavailable;

        StubClient() {
            super(null);
        }

        @Override
        public Optional<InstrumentListing> fetch() {
            if (unavailable) {
                throw new InstrumentListingUnavailableException("stub", null);
            }
            return Optional.ofNullable(listing);
        }
    }

    private final StubClient priceService = new StubClient();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private MockMvc mockMvc;
    private InstrumentSync sync;
    private Instant downloaded = DOWNLOADED;

    @BeforeEach
    void twentyListedInstruments() {
        assertTrue(leadership.holds(Role.SCHEDULER)); // the age is reported by the leader only
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        sync = new InstrumentSync(priceService, jdbc, transactionManager, leadership, meters,
                Clock.fixed(DOWNLOADED.plus(Duration.ofHours(2)), ZoneOffset.UTC), true, new BigDecimal("0.10"), Duration.ofDays(7));
        jdbc.execute("truncate table instrument");
        jdbc.update("insert into instrument (symbol, name) values ('BTCUSD', 'Bitcoin')");
        base().forEach(i -> jdbc.update(
                "insert into instrument (symbol, name, listed) values (?, ?, true)", i.getSymbol(), i.getName()));
        logs.start();
        ((Logger) LoggerFactory.getLogger(InstrumentSync.class)).addAppender(logs);
    }

    @AfterEach
    void stopLogs() {
        ((Logger) LoggerFactory.getLogger(InstrumentSync.class)).detachAppender(logs);
    }

    /** AC-2 */
    @Test
    void newSymbolBecomesTradable() throws Exception {
        assertRefused("NEWCO");
        List<Instrument> listing = base();
        listing.add(instrument("NEWCO", "Newly Listed Co"));

        assertEquals(Outcome.APPLIED, run(listing));

        assertEquals("Newly Listed Co", row("NEWCO").get("name"));
        assertEquals(true, row("NEWCO").get("active"));
        assertEquals(List.of("NEWCO"), tradable("NEWCO"));
        assertEquals(201, create("NEWCO").getStatus());
        assertEquals(1, runs(Outcome.APPLIED));
        assertEquals(7200, meters.get("oms.instrument_sync.listing.age").gauge().value());
    }

    /** AC-3 */
    @Test
    void delistedSymbolIsRefused() throws Exception {
        MockHttpServletResponse open = create("F");
        assertEquals(201, open.getStatus(), open.getContentAsString());
        String orderId = JsonPath.read(open.getContentAsString(), "$.id");
        List<Map<String, Object>> order = jdbc.queryForList("select * from orders where order_id = ?", orderId);
        int events = events(orderId);

        assertEquals(Outcome.APPLIED, run(without("F")));

        assertEquals(false, row("F").get("active"));
        assertTrue(row("F").get("delisted_at") != null);
        assertEquals(List.of("S1"), tradable("F", "S1"));
        assertRefused("F");
        assertEquals(order, jdbc.queryForList("select * from orders where order_id = ?", orderId));
        assertEquals(events, events(orderId));
    }

    /** AC-4 */
    @Test
    void relistedSymbolIsActiveWithTheNewName() throws Exception {
        run(without("F"));
        List<Instrument> listing = without("F");
        listing.add(instrument("F", "Another Company"));

        assertEquals(Outcome.APPLIED, run(listing));

        assertEquals("Another Company", row("F").get("name"));
        assertEquals(true, row("F").get("active"));
        assertEquals(null, row("F").get("delisted_at"));
        assertEquals(List.of("F"), tradable("F"));
        // and it can be delisted again
        assertEquals(Outcome.APPLIED, run(without("F")));
        assertEquals(false, row("F").get("active"));
    }

    /** AC-5 */
    @Test
    void operatorDecisionsAreKept() throws Exception {
        jdbc.update("update instrument set active = false where symbol = 'S2'");
        jdbc.update("insert into instrument (symbol, name) values ('OWN', 'Added by a changeset')");

        assertEquals(Outcome.UNCHANGED, run(base())); // S2 is listed, BTCUSD and OWN are not

        assertEquals(List.of("BTCUSD", "OWN"), tradable("S2", "BTCUSD", "OWN"));
    }

    /** AC-6 */
    @Test
    void noAnswerChangesNothing() throws Exception {
        List<Map<String, Object>> before = rows();

        priceService.listing = null;
        assertEquals(Outcome.NO_LISTING, sync.run());
        priceService.unavailable = true;
        assertEquals(Outcome.UNAVAILABLE, sync.run());

        assertEquals(before, rows());
        assertEquals(1, runs(Outcome.NO_LISTING));
        assertEquals(1, runs(Outcome.UNAVAILABLE));
        assertTrue(Double.isNaN(meters.get("oms.instrument_sync.listing.age").gauge().value()));
        assertEquals(201, create("F").getStatus());

        priceService.unavailable = false;
        assertEquals(Outcome.APPLIED, run(without("F")), "the next run applies");
    }

    /** AC-6: a database error rolls the whole run back. */
    @Test
    void databaseErrorChangesNothing() {
        List<Map<String, Object>> before = rows();
        jdbc.execute("alter table instrument add constraint ck_test_no_newco check (symbol <> 'NEWCO')");
        try {
            List<Instrument> listing = without("F");
            listing.add(instrument("NEWCO", "Newly Listed Co"));

            assertEquals(Outcome.FAILED, run(listing));
        } finally {
            jdbc.execute("alter table instrument drop constraint ck_test_no_newco");
        }
        assertEquals(before, rows());
        assertEquals(1, runs(Outcome.FAILED));
    }

    /** AC-7: 3 of 20 is more than a tenth; the addition is not applied either. */
    @Test
    void tooManyDelistingsAreRefused() {
        List<Map<String, Object>> before = rows();
        List<Instrument> listing = without("F", "S1", "S2");
        listing.add(instrument("NEWCO", "Newly Listed Co"));

        assertEquals(Outcome.REFUSED, run(listing));

        assertEquals(before, rows());
        assertEquals(1, runs(Outcome.REFUSED));
        assertTrue(logs.list.stream().anyMatch(e -> e.getLevel() == Level.WARN
                && e.getFormattedMessage().contains("deactivate 3 of 20 active listed instruments")), logs.list.toString());
    }

    /** AC-7: exactly a tenth is applied. */
    @Test
    void limitIsInclusive() {
        assertEquals(Outcome.APPLIED, run(without("F", "S1")));
        assertEquals(false, row("S1").get("active"));
    }

    /** AC-7 */
    @Test
    void emptyListingIsRefused() {
        List<Map<String, Object>> before = rows();

        assertEquals(Outcome.REFUSED, run(List.of()));
        assertEquals(Outcome.REFUSED, run(List.of(instrument(" ", "no symbol"))));

        assertEquals(before, rows());
    }

    /** AC-13: the clock is at two hours after DOWNLOADED. */
    @Test
    void oldListingIsRefused() {
        List<Map<String, Object>> before = rows();
        Instant oldest = DOWNLOADED.plus(Duration.ofHours(2)).minus(Duration.ofDays(7));
        List<Instrument> listing = without("F");
        listing.add(instrument("NEWCO", "Newly Listed Co"));

        downloaded = oldest.minusSeconds(1);
        assertEquals(Outcome.STALE, run(listing));

        assertEquals(before, rows());
        assertEquals(1, runs(Outcome.STALE));
        assertTrue(logs.list.stream().anyMatch(e -> e.getLevel() == Level.WARN
                && e.getFormattedMessage().contains("2026-12-21T07:59:59Z")
                && e.getFormattedMessage().contains("oms.instrument-sync.max-listing-age")), logs.list.toString());

        downloaded = oldest;
        assertEquals(Outcome.APPLIED, run(listing), "exactly the maximum age is applied");
    }

    /** AC-8: xmin, the transaction that wrote a row, stays the same for every row. */
    @Test
    void sameListingWritesNoRow() {
        List<Instrument> listing = without("F");
        listing.add(instrument("NEWCO", "Newly Listed Co"));
        run(listing);
        String versions = "select symbol, xmin::text as version from instrument order by symbol";
        List<Map<String, Object>> before = jdbc.queryForList(versions);

        assertEquals(Outcome.UNCHANGED, run(listing));

        assertEquals(before, jdbc.queryForList(versions));
    }

    /** Values the table cannot hold, and a repeated symbol, do not fail the run. */
    @Test
    void unusableEntriesAreSkipped() {
        List<Instrument> listing = base();
        listing.add(instrument("X".repeat(256), "symbol too long"));
        listing.add(instrument("LONG", "n".repeat(300)));
        listing.add(instrument("TWICE", "first"));
        listing.add(instrument("TWICE", "second"));
        listing.add(instrument("NONAME", null));
        listing.add(null);
        listing.add(instrument("NUL\0", "symbol with a NUL character"));
        listing.add(instrument("NULNAME", "with\0a NUL character"));

        assertEquals(Outcome.APPLIED, run(listing));

        assertEquals(21 + 4, rows().size());
        assertEquals("n".repeat(255), row("LONG").get("name"));
        assertEquals("first", row("TWICE").get("name"));
        assertEquals("witha NUL character", row("NULNAME").get("name"));
        assertEquals(null, row("NONAME").get("name"));
    }

    /** AC-10 */
    @Test
    void fullListingIsFast() throws Exception {
        List<Instrument> listing = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                getClass().getClassLoader().getResourceAsStream("db/changelog/data/029-instrument-listing.csv"),
                StandardCharsets.UTF_8))) {
            reader.lines().skip(1).map(line -> line.split(",", -1)).forEach(f -> listing.add(instrument(f[0], f[1])));
        }
        jdbc.execute("truncate table instrument");

        long started = System.nanoTime();
        assertEquals(Outcome.APPLIED, run(listing));
        Duration filled = Duration.ofNanos(System.nanoTime() - started);
        started = System.nanoTime();
        assertEquals(Outcome.UNCHANGED, run(listing));
        Duration unchanged = Duration.ofNanos(System.nanoTime() - started);

        assertEquals(14_570, rows().size());
        assertTrue(filled.compareTo(Duration.ofSeconds(15)) < 0, "filling took " + filled);
        assertTrue(unchanged.compareTo(Duration.ofSeconds(5)) < 0, "a run without a change took " + unchanged);
    }

    // --- helpers -------------------------------------------------------------------------------

    private static Instrument instrument(String symbol, String name) {
        return Instrument.builder().symbol(symbol).name(name).build();
    }

    /** F and S1 to S19. */
    private static List<Instrument> base() {
        List<Instrument> base = new ArrayList<>(List.of(instrument("F", "Ford Motor Company")));
        for (int i = 1; i < 20; i++) {
            base.add(instrument("S" + i, "Company " + i));
        }
        return base;
    }

    private static List<Instrument> without(String... symbols) {
        List<Instrument> listing = base();
        listing.removeIf(i -> List.of(symbols).contains(i.getSymbol()));
        return listing;
    }

    private Outcome run(List<Instrument> instruments) {
        priceService.listing = InstrumentListing.builder()
                .downloadedAt(downloaded.atOffset(ZoneOffset.UTC)).instruments(instruments).build();
        return sync.run();
    }

    private double runs(Outcome outcome) {
        return meters.get("oms.instrument_sync.runs").tag("outcome", outcome.name()).counter().count();
    }

    private Map<String, Object> row(String symbol) {
        return jdbc.queryForMap("select * from instrument where symbol = ?", symbol);
    }

    private List<Map<String, Object>> rows() {
        return jdbc.queryForList("select * from instrument order by symbol");
    }

    private int events(String orderId) {
        return jdbc.queryForObject("select count(*) from order_events where order_id = ?", Integer.class, orderId);
    }

    private List<String> tradable(String... symbols) throws Exception {
        String body = mockMvc.perform(get("/api/query/instruments").param("symbols", String.join(",", symbols)))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$[*].symbol");
    }

    private void assertRefused(String symbol) throws Exception {
        MockHttpServletResponse response = create(symbol);
        assertEquals(400, response.getStatus(), response.getContentAsString());
        String message = JsonPath.read(response.getContentAsString(), "$.message");
        assertTrue(message.contains("Unknown or inactive instrument: " + symbol), message);
    }

    private MockHttpServletResponse create(String symbol) throws Exception {
        String id = UUID.randomUUID().toString();
        return mockMvc.perform(post("/api/command/execute").contentType(MediaType.APPLICATION_JSON).content("""
                {"type":"OrderCreateCmd","apiVersion":"1.0.0","commandId":"CMD-%1$s","correlationId":"COR-%1$s",
                 "order":{"sessionId":"SES-SYNC","clOrdId":"CL-%1$s","account":"ACC-1","symbol":"%2$s","side":"BUY",
                 "ordType":"LIMIT","orderQty":100,"price":12,"timeInForce":"DAY"}}""".formatted(id, symbol)))
                .andReturn().getResponse();
    }
}
