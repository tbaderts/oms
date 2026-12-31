package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.omslab.common.model.State;
import org.omslab.common.model.cmd.OrdType;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.cmd.Side;
import org.omslab.common.model.cmd.TimeInForce;
import org.omslab.common.model.msg.CommandHeader;
import org.omslab.core.model.CommandSource;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.security.OmsRole;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.omslab.core.service.endofday.OrderExpiryService;
import org.omslab.core.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import org.slf4j.LoggerFactory;

import com.jayway.jsonpath.JsonPath;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * SPEC-0098 AC-1, AC-2, AC-3, AC-7 and AC-8 through the real filter chain and decoder, with tokens
 * from the local {@link TestJwtIssuer} carrying {@code realm_access.roles}: a client cannot act as
 * the venue or as operations, the venue cannot create, and the Kafka and scheduler paths are not
 * role-checked.
 *
 * <p>Runs in the default world (SPEC-0113): the expiry job acts on every due order in the database,
 * which other classes' leftover orders do not disturb, and no other writer runs while this class runs.
 */
class CommandAuthorizationIntegrationTest extends AbstractFillFlowIntegrationTest {

    private static final TestJwtIssuer ISSUER = TestJwtIssuer.shared();
    private static final String ACCOUNT = "ACC-SMOKE";


    @Autowired JdbcTemplate jdbc;
    @Autowired io.micrometer.core.instrument.MeterRegistry meterRegistry;
    @Autowired CommandDispatcher commandDispatcher;
    @Autowired OrderExpiryService orderExpiryService;
    @Autowired OrderEventRepository orderEventRepository;

    private MockMvc secured;

    @BeforeEach
    void securedMockMvc() {
        noAmbientCaller();
        secured = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
    }

    /** The eleven venue and ops commands, each with a body that passes validation, for this order. */
    static Stream<Arguments> venueAndOpsCommands() {
        return Stream.of(
                "{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%s\"}",
                "{\"type\":\"OrderRejectCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%s\",\"text\":\"forged\"}",
                "{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"execution\":{\"symbol\":\"AAPL\",\"execId\":\"%1$s-F1\",\"orderId\":\"%1$s\","
                        + "\"lastQty\":10,\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}",
                "{\"type\":\"OrderCancelCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%s\"}",
                "{\"type\":\"OrderCancelRejectCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%s\"}",
                "{\"type\":\"OrderReplaceCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%s\"}",
                "{\"type\":\"ExecutionBustCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%1$s\",\"executionId\":\"%1$s-F1\"}",
                "{\"type\":\"ExecutionWhackCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%1$s\",\"executionId\":\"%1$s-F1\"}",
                "{\"type\":\"ExecutionCorrectCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%1$s\",\"execRefId\":\"%1$s-F1\",\"execId\":\"%1$s-F2\","
                        + "\"lastQty\":5,\"lastPx\":171}",
                "{\"type\":\"OrderExpireCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%s\"}",
                "{\"type\":\"OrderCloseCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"%s\"}")
                .map(body -> Arguments.of(body.substring(9, body.indexOf('"', 9)), body));
    }

    /** AC-1 */
    @ParameterizedTest(name = "{0}")
    @MethodSource("venueAndOpsCommands")
    void clientTokenIsForbiddenEveryVenueAndOpsCommand(String type, String template) throws Exception {
        String client = ISSUER.bearer("client-1", OmsRole.CLIENT);
        String orderId = create(client);
        Map<String, Object> before = records(orderId);

        MockHttpServletResponse answer = execute(template.formatted(orderId), client);

        assertEquals(403, answer.getStatus(), answer.getContentAsString());
        assertEquals("urn:oms:error:forbidden", JsonPath.read(answer.getContentAsString(), "$.type"));
        assertEquals("Command type " + type + " requires one of the roles ["
                        + (List.of("ExecutionBustCmd", "ExecutionWhackCmd", "ExecutionCorrectCmd", "OrderExpireCmd", "OrderCloseCmd")
                                .contains(type) ? "oms-ops" : "oms-venue") + "]",
                JsonPath.read(answer.getContentAsString(), "$.detail"));
        assertEquals(before, records(orderId), "nothing applied for " + type);
        assertEquals(1, commandLogRows(orderId, "FORBIDDEN"), "the refusal is recorded (SPEC-0146)");
    }

    /** AC-2 */
    @Test
    void clientTokenCreatesCancelsAndReplaces() throws Exception {
        String client = ISSUER.bearer("client-1", OmsRole.CLIENT);
        String toCancel = acceptedOverKafka(create(client));
        String toReplace = acceptedOverKafka(create(client));

        MockHttpServletResponse cancel = execute("{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"" + toCancel + "\"}", client);
        assertApplied(cancel, 200, toCancel);

        MockHttpServletResponse replace = execute(
                "{\"type\":\"OrderReplaceRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"" + toReplace + "\",\"orderQty\":20}", client);
        assertApplied(replace, 200, toReplace);
    }

    /** AC-3 */
    @Test
    void venueTokenAcceptsAndFillsButCannotCreate() throws Exception {
        String orderId = create(ISSUER.bearer("client-1", OmsRole.CLIENT));
        String venue = ISSUER.bearer("venue-1", OmsRole.VENUE);

        assertApplied(execute("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"" + orderId + "\"}", venue), 200, orderId);
        MockHttpServletResponse fill = execute("{\"type\":\"ExecutionCreateCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"execution\":{\"symbol\":\"AAPL\",\"execId\":\""
                + orderId + "-V1\",\"orderId\":\"" + orderId + "\",\"lastQty\":10,\"lastPx\":170,\"execType\":\"F\",\"lastMkt\":\"XSIM\"}}",
                venue);
        assertEquals(201, fill.getStatus(), fill.getContentAsString());
        assertEquals("OK", JsonPath.read(fill.getContentAsString(), "$.status"));
        assertEquals(State.FILLED, state(orderId));

        int orders = jdbc.queryForObject("select count(*) from orders", Integer.class);
        String clOrdId = "CL-AUTHZ-" + UUID.randomUUID();
        MockHttpServletResponse create = execute(createBody(clOrdId), venue);
        assertEquals(403, create.getStatus(), create.getContentAsString());
        assertEquals("urn:oms:error:forbidden", JsonPath.read(create.getContentAsString(), "$.type"));
        assertEquals(orders, jdbc.queryForObject("select count(*) from orders", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from orders where cl_ord_id = ?", Integer.class, clOrdId));
    }

    /** AC-7: the venue's answers over Kafka and the expiry job are applied with no role check, as before. */
    @Test
    void kafkaAndSchedulerCommandsAreNotRoleChecked() throws Exception {
        String orderId = create(ISSUER.bearer("client-1", OmsRole.CLIENT));
        send(orderId, new org.omslab.common.model.msg.OrderAcceptCmd(simulator(), orderId));
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " accepted over Kafka");
        var fill = fill(orderId + "-K1", orderId, "10");
        fill.setHeader(simulator());
        send(orderId, fill);
        awaitUntil(() -> state(orderId) == State.FILLED, orderId + " filled over Kafka");
        for (Event type : List.of(Event.ACK, Event.FILL)) {
            OrderEvent event = event(orderId, type);
            assertEquals(CommandSource.KAFKA, event.getSource(), type.name());
            assertEquals("sim-1", event.getPrincipal(), type.name());
        }

        String gtd = createLiveGtd(Instant.now().plusSeconds(60));
        orderExpiryService.expireDue(Instant.now().plusSeconds(120));
        awaitUntil(() -> state(gtd) == State.EXP, gtd + " expired");
        OrderEvent expired = event(gtd, Event.EXP);
        assertEquals(CommandSource.SCHEDULER, expired.getSource());
        assertEquals("oms-core:expiry", expired.getPrincipal());
    }

    /** AC-8, changed by SPEC-0146: a refused command writes exactly one WARN line on the request path, and one row. */
    @Test
    void refusalWritesOneWarnLine() throws Exception {
        String client = ISSUER.bearer("client-1", OmsRole.CLIENT);
        String orderId = create(client);

        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        root.addAppender(logs);
        MockHttpServletResponse refused;
        try {
            refused = execute("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"" + orderId + "\"}", client);
        } finally {
            root.detachAppender(logs);
        }
        assertEquals(403, refused.getStatus());
        String thread = Thread.currentThread().getName();
        List<ILoggingEvent> warnings = logs.list.stream()
                .filter(line -> line.getLevel().isGreaterOrEqual(Level.WARN) && thread.equals(line.getThreadName()))
                .toList();
        assertEquals(1, warnings.size(), "one WARN line for the refusal: " + warnings);
        String line = warnings.get(0).getFormattedMessage();
        assertTrue(line.contains("principal=client-1") && line.contains("type=OrderAcceptCmd")
                && line.contains("orderId=" + orderId), line);

        // A token with a valid signature but no OMS role at all.
        assertEquals(403, execute("{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"orderId\":\"" + orderId + "\"}",
                ISSUER.bearer("nobody")).getStatus());

        assertEquals(2, commandLogRows(orderId, "FORBIDDEN"), "one row per refused command");
        assertEquals(1, commandLogRows(orderId, "APPLIED"), "the create");
    }

    /** SPEC-0146 AC-5: who tried what is recorded, with what was sent. */
    @Test
    void aForbiddenCommandLeavesOneRow() throws Exception {
        String orderId = create(ISSUER.bearer("client-1", OmsRole.CLIENT));
        int events = count("select count(*) from order_events where order_id = ?", orderId);
        String commandId = "FB-" + UUID.randomUUID();

        MockHttpServletResponse answer = execute("{\"type\":\"OrderRejectCmd\",\"commandId\":\"" + commandId
                + "\",\"orderId\":\"" + orderId + "\",\"text\":\"forged\"}", ISSUER.bearer("client-2", OmsRole.CLIENT));

        assertEquals(403, answer.getStatus(), answer.getContentAsString());
        assertEquals("urn:oms:error:forbidden", JsonPath.read(answer.getContentAsString(), "$.type"));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select type, order_id, source, principal, outcome, reason, order_version, payload ->> 'type' as sent_type, "
                        + "payload ->> 'orderId' as sent_order, payload ->> 'text' as sent_text "
                        + "from command_log where command_id = ?", commandId);
        assertEquals(1, rows.size());
        Map<String, Object> row = rows.getFirst();
        assertEquals("OrderRejectCmd", row.get("type"));
        assertEquals(orderId, row.get("order_id"));
        assertEquals("REST", row.get("source"));
        assertEquals("client-2", row.get("principal"));
        assertEquals("FORBIDDEN", row.get("outcome"));
        assertTrue(((String) row.get("reason")).contains("oms-venue"), "names the role: " + row.get("reason"));
        assertNull(row.get("order_version"));
        assertEquals("OrderRejectCmd", row.get("sent_type"));
        assertEquals(orderId, row.get("sent_order"));
        assertEquals("forged", row.get("sent_text"));
        assertEquals(events, count("select count(*) from order_events where order_id = ?", orderId), "no event");
    }

    /** SPEC-0146: a refused caller cannot keep itself out of the log with an id the columns cannot hold. */
    @Test
    void aForbiddenCommandWithAnUnstorableIdStillLeavesARow() throws Exception {
        String mark = "X" + UUID.randomUUID();
        double failures = meterRegistry.counter("oms.command_log.write_failures").count();

        // An id over the contract's limit is a 400 for every caller (SPEC-0150): the body is checked first.
        assertEquals(400, execute("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + mark + "\",\"orderId\":\"" + "x".repeat(256) + "\"}",
                ISSUER.bearer("nobody")).getStatus());

        String longest = mark + "x".repeat(255 - mark.length());
        for (String orderId : List.of(longest, mark + "\\u0000\\nforged")) {
            assertEquals(403, execute("{\"type\":\"OrderAcceptCmd\",\"commandId\":\"" + mark + "\\u0000\",\"orderId\":\"" + orderId + "\"}",
                    ISSUER.bearer("nobody")).getStatus());
        }

        List<String> stored = jdbc.queryForList(
                "select order_id from command_log where command_id = ? and outcome = 'FORBIDDEN' order by id", String.class, mark + "_");
        assertEquals(List.of(longest, mark + "__forged"), stored);
        assertEquals(failures, meterRegistry.counter("oms.command_log.write_failures").count());
    }

    // --- helpers -------------------------------------------------------------------------------

    private MockHttpServletResponse execute(String body, String bearer) throws Exception {
        return secured.perform(post("/api/command/execute").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
    }

    /** Creates an order over REST with this token and returns its id; asserts the 201 of AC-2. */
    private String create(String bearer) throws Exception {
        MockHttpServletResponse created = execute(createBody("CL-AUTHZ-" + UUID.randomUUID()), bearer);
        assertEquals(201, created.getStatus(), created.getContentAsString());
        assertEquals("OK", JsonPath.read(created.getContentAsString(), "$.status"));
        String orderId = JsonPath.read(created.getContentAsString(), "$.id");
        assertNotNull(orderId);
        return orderId;
    }

    private static String createBody(String clOrdId) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\",\"order\":{\"sessionId\":\"SES-AUTHZ\",\"clOrdId\":\"" + clOrdId
                + "\",\"account\":\"" + ACCOUNT + "\",\"symbol\":\"AAPL\",\"side\":\"BUY\",\"ordType\":\"LIMIT\","
                + "\"orderQty\":10,\"price\":170,\"timeInForce\":\"DAY\"}}";
    }

    private String acceptedOverKafka(String orderId) throws Exception {
        send(orderId, new org.omslab.common.model.msg.OrderAcceptCmd(TestCommands.header(), orderId));
        awaitUntil(() -> state(orderId) == State.LIVE, orderId + " LIVE");
        return orderId;
    }

    private static void assertApplied(MockHttpServletResponse answer, int status, String id) throws Exception {
        String body = answer.getContentAsString();
        assertEquals(status, answer.getStatus(), body);
        assertEquals("OK", JsonPath.read(body, "$.status"));
        assertEquals(id, JsonPath.read(body, "$.id"));
        assertTrue(((Number) JsonPath.read(body, "$.orderVersion")).longValue() > 0, body);
    }

    /** The order's state, version and its rows in every table a command writes to. */
    private Map<String, Object> records(String orderId) {
        Map<String, Object> order = jdbc.queryForMap("select state, version from orders where order_id = ?", orderId);
        long version = ((Number) order.get("version")).longValue();
        return Map.of(
                "state", order.get("state"),
                "version", version,
                "order_events", count("select count(*) from order_events where order_id = ?", orderId),
                "command_log", commandLogRows(orderId, "APPLIED"),
                "executions", count("select count(*) from executions where order_id = ?", orderId),
                // Rows are deleted once published, so count those staged beyond the version seen.
                "outbox", jdbc.queryForObject("select count(*) from outbox where order_id = ? and order_version > ?",
                        Integer.class, orderId, version));
    }

    private int commandLogRows(String orderId, String outcome) {
        return jdbc.queryForObject("select count(*) from command_log where order_id = ? and outcome = ?", Integer.class, orderId, outcome);
    }

    private int count(String sql, String orderId) {
        return jdbc.queryForObject(sql, Integer.class, orderId);
    }

    private static CommandHeader simulator() {
        return CommandHeader.newBuilder()
                .setCommandId(UUID.randomUUID().toString())
                .setSentAt(Instant.now())
                .setProducer("sim-1")
                .build();
    }

    private String createLiveGtd(Instant expireTime) throws Exception {
        var order = new org.omslab.common.model.cmd.Order()
                .clOrdId("CL-" + UUID.randomUUID()).sessionId("SES-AUTHZ").account(ACCOUNT).symbol("AAPL")
                .side(Side.BUY).ordType(OrdType.LIMIT).price(new BigDecimal("170")).orderQty(new BigDecimal("100"))
                .timeInForce(TimeInForce.GOOD_TILL_DATE)
                .expireTime(OffsetDateTime.ofInstant(expireTime, ZoneOffset.UTC));
        CommandDispatch outcome = commandDispatcher.dispatch(
                new OrderCreateCmd().type("OrderCreateCmd").order(order), CommandOrigin.rest(null, Instant.now()));
        assertTrue(outcome instanceof CommandDispatch.Applied, "created: " + outcome);
        return acceptedOverKafka(outcome.orderId());
    }

    private OrderEvent event(String orderId, Event type) {
        return orderEventRepository.findByOrderIdOrderByVersionAsc(orderId).stream()
                .filter(e -> e.getEvent() == type)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + type + " event for " + orderId));
    }
}
