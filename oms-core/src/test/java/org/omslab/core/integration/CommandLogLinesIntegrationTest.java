package org.omslab.core.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import org.omslab.common.model.State;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.cmd.TimeInForce;
import org.omslab.common.model.msg.ExecutionCreateCmd;
import org.omslab.common.model.msg.OrderAcceptCmd;
import org.omslab.common.model.msg.OrderCancelRequestCmd;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.omslab.core.service.endofday.OrderExpiryService;
import org.omslab.core.support.CommandPathLog.Line;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import com.jayway.jsonpath.JsonPath;

import ch.qos.logback.classic.Level;

/** SPEC-0141: a command logs one line at INFO or above, the dispatcher's, whatever becomes of it. */
class CommandLogLinesIntegrationTest extends AbstractCommandLogLinesIntegrationTest {

    @Autowired OrderExpiryService orderExpiryService;
    @Value("${spring.datasource.url}") String databaseUrl;

    /** AC-1. */
    @Test
    void anAcceptedCreateLogsOneInfoLine() throws Exception {
        var answer = postCommand(createJson("CL-" + UUID.randomUUID(), "\"ordType\":\"MARKET\""));

        assertThat(answer.getStatus()).as(answer.getContentAsString()).isEqualTo(201);
        String orderId = JsonPath.read(answer.getContentAsString(), "$.id");
        awaitPublished(orderId);
        Line line = onlyLineAbout(orderId);
        assertThat(line.level()).isEqualTo(Level.INFO);
        assertThat(line.message()).startsWith("OrderCreateCmd applied: orderId=" + orderId + " version=1 ")
                .contains("account=ACC-TREE", "symbol=AAPL", "side=BUY", "orderQty=100", "ordType=MARKET");
        assertThat(createLines()).as("before the id is assigned, no line names the order").containsExactly(line);
    }

    /** AC-2. */
    @Test
    void anAppliedFillOverKafkaLogsOneInfoLine() throws Exception {
        String orderId = createLiveOrder();
        awaitPublished(orderId);
        log.clear();

        send(orderId, fill(orderId + "-E1", orderId, "40"));
        awaitOutcomeLine(orderId);
        awaitPublished(orderId);

        Line line = onlyLineAbout(orderId);
        assertThat(line.level()).isEqualTo(Level.INFO);
        assertThat(line.message()).startsWith("ExecutionCreateCmd applied: orderId=" + orderId + " version=")
                .containsPattern("execId=" + orderId + "-E1 lastQty=40[.0]* lastPx=170[.0]* cumQty=40[.0]* leavesQty=60[.0]* state=LIVE");
    }

    /** AC-3, over REST and over Kafka. */
    @Test
    void aRefusedCommandLogsOneWarn() throws Exception {
        String orderId = createLiveOrder();
        appliedOk(cancelRequest(orderId));
        awaitPublished(orderId);
        log.clear();

        assertThat(postCommand("{\"type\":\"OrderCancelRequestCmd\",\"commandId\":\"" + java.util.UUID.randomUUID() + "\",\"apiVersion\":\"1.0.0\",\"orderId\":\"" + orderId + "\"}").getStatus())
                .isEqualTo(400);
        assertRefused(onlyLineAbout(orderId), orderId);
        log.clear();

        send(orderId, new OrderCancelRequestCmd(TestCommands.header(), orderId));
        awaitOutcomeLine(orderId);
        assertRefused(onlyLineAbout(orderId), orderId);
    }

    /** AC-3 for a refused fact of the venue, which is kept on the dead-letter topic (SPEC-0135). */
    @Test
    void aRefusedVenueFactLogsOneWarnOnTheCommandPath() throws Exception {
        String orderId = createLiveOrder();
        awaitPublished(orderId);
        log.clear();

        send(orderId, new OrderAcceptCmd(TestCommands.header(), orderId));
        awaitOutcomeLine(orderId);

        Line line = onlyLineAbout(orderId);
        assertThat(line.level()).isEqualTo(Level.WARN);
        assertThat(line.message()).startsWith("OrderAcceptCmd refused: orderId=" + orderId + " reason=");
    }

    /** AC-4. */
    @Test
    void aRepeatedFillLogsOneInfoLine() throws Exception {
        String orderId = createLiveOrder();
        send(orderId, fill(orderId + "-E1", orderId, "10"));
        awaitUntil(() -> executionCount(orderId) == 1, "the first fill");
        awaitPublished(orderId);
        log.clear();

        send(orderId, fill(orderId + "-E1", orderId, "10"));
        awaitOutcomeLine(orderId);

        Line line = onlyLineAbout(orderId);
        assertThat(line.level()).isEqualTo(Level.INFO);
        assertThat(line.message()).startsWith("ExecutionCreateCmd repeated: orderId=" + orderId + " commandId=");
    }

    /** As AC-4 over REST, where the answer to a repeated commandId is a 409 from the exception handler. */
    @Test
    void aRepeatedCommandIdOverRestLogsOneInfoLine() throws Exception {
        String orderId = createLiveOrder();
        String request = "{\"type\":\"OrderCancelRequestCmd\",\"apiVersion\":\"1.0.0\",\"commandId\":\"C-" + orderId
                + "\",\"orderId\":\"" + orderId + "\"}";
        assertThat(postCommand(request).getStatus()).isEqualTo(200);
        log.clear();

        assertThat(postCommand(request).getStatus()).isEqualTo(409);

        assertThat(onlyLineAbout(orderId).message()).startsWith("OrderCancelRequestCmd repeated: ");
    }

    /** AC-5, over REST and over Kafka. */
    @Test
    void aTaskThatThrowsLogsOneError() throws Exception {
        String orderId = createLiveOrder();
        awaitPublished(orderId);
        doThrow(new NullPointerException("a bug")).when(persistExecutionTask)
                .execute(argThat(context -> context != null && orderId.equals(context.getOrder().getOrderId())));
        log.clear();

        assertThat(postFill(orderId + "-E1", orderId, "10", null)).isEqualTo(500);
        assertFault(orderId);
        log.clear();

        send(orderId, fill(orderId + "-E2", orderId, "10"));
        awaitOutcomeLine(orderId);
        assertFault(orderId);
    }

    /** AC-6: each failed attempt of a fill behind a held row lock is one WARN; the last attempt applies it. */
    @Test
    void aLockTimeoutThatIsRetriedLogsOneWarn() throws Exception {
        String orderId = createLiveOrder();
        awaitPublished(orderId);
        log.clear();
        ExecutionCreateCmd fill = fill(orderId + "-E1", orderId, "10");

        try (Connection holder = lockOrder(orderId)) {
            assertThat(postFill(orderId + "-R1", orderId, "10", null)).isEqualTo(409);
            assertLostRace(onlyLineAbout(orderId), orderId);
            log.clear();

            send(orderId, fill);
            awaitUntil(() -> linesAbout(orderId).size() >= 2, "two failed attempts");
            holder.rollback();
        }
        awaitUntil(() -> executionCount(orderId) == 1, "the fill applied");
        awaitUntil(() -> linesAbout(orderId).getLast().level() == Level.INFO, "the applied line");

        List<Line> lines = linesAbout(orderId);
        lines.subList(0, lines.size() - 1).forEach(line -> assertLostRace(line, orderId));
        int failed = jdbc.queryForObject("select count(*) from command_log where command_id = ? and outcome = 'FAILED'",
                Integer.class, fill.getHeader().getCommandId());
        assertThat(lines).as("one WARN per failed attempt, one INFO for the fill").hasSize(failed + 1);
    }

    /** AC-7: with everything at DEBUG, each line of a dispatch names the command and the order. */
    @Test
    void everyLineOfADispatchCarriesTheIds() throws Exception {
        log.debug();

        // REST: a create, which has no order id until it is assigned.
        String created = JsonPath.read(postCommand(createJson("CL-" + UUID.randomUUID(),
                "\"ordType\":\"LIMIT\",\"price\":170", "\"commandId\":\"C-LOG\",\"correlationId\":\"R-LOG\",")).getContentAsString(), "$.id");
        List<Line> create = dispatchLines(Thread.currentThread().getName());
        assertThat(create).hasSizeGreaterThan(5).allSatisfy(line -> assertThat(line.mdc())
                .containsEntry("commandType", "OrderCreateCmd").containsEntry("commandId", "C-LOG").containsEntry("correlationId", "R-LOG"));
        assertThat(create.stream().dropWhile(line -> !line.mdc().containsKey("orderId")))
                .as("from the id's assignment on").hasSizeGreaterThan(3)
                .allSatisfy(line -> assertThat(line.mdc()).containsEntry("orderId", created));
        log.clear();

        // A create that brings its own id has it in every line.
        String chosen = "OWN-" + UUID.randomUUID();
        assertThat(postCommand(createJson("CL-" + UUID.randomUUID(),
                "\"ordType\":\"LIMIT\",\"price\":170,\"orderId\":\"" + chosen + "\"")).getStatus()).isEqualTo(201);
        assertThat(dispatchLines(Thread.currentThread().getName())).hasSizeGreaterThan(5)
                .allSatisfy(line -> assertThat(line.mdc()).containsEntry("orderId", chosen));
        log.clear();

        // Kafka: the venue's acknowledgement.
        OrderAcceptCmd accept = new OrderAcceptCmd(TestCommands.header(), created);
        accept.getHeader().setCorrelationId("R-KAFKA");
        send(created, accept);
        awaitOutcomeLine(created);
        List<Line> accepted = dispatchLines(linesAbout(created).getFirst().thread());
        assertThat(accepted).hasSizeGreaterThan(5).allSatisfy(line -> assertThat(line.mdc())
                .containsEntry("commandType", "OrderAcceptCmd").containsEntry("orderId", created)
                .containsEntry("commandId", accept.getHeader().getCommandId()).containsEntry("correlationId", "R-KAFKA"));

        // The scheduler: an expiry.
        String due = dueOrder();
        log.clear();
        orderExpiryService.expireDue(Instant.now());
        List<Line> expired = dispatchLines(Thread.currentThread().getName()).stream()
                .filter(line -> !line.logger().equals(OrderExpiryService.class.getName())).toList();
        assertThat(expired).hasSizeGreaterThan(5).allSatisfy(line -> assertThat(line.mdc())
                .containsEntry("commandType", "OrderExpireCmd").containsKeys("orderId", "commandId"));
        assertThat(expired).anySatisfy(line -> assertThat(line.mdc()).containsEntry("orderId", due));
    }

    /** The sweep: over whole lifecycles there are as many lines at INFO or above as commands sent. */
    @Test
    void aFullLifecycleLogsOneLinePerCommand() throws Exception {
        String client = createClientOrder("1000"); // 1
        String market = ack(placed(client, "400")); // 2 place, 3 ack
        send(market, fill(market + "-F1", market, "100")); // 4
        awaitUntil(() -> executionCount(market) == 1, "the fill over Kafka");
        awaitUntil(() -> linesAbout(client, market).size() == 4, "its line");
        assertThat(postCommand(bustJson("ExecutionBustCmd", market, market + "-F1", null)).getStatus()).isEqualTo(200); // 5
        fillMarket(market + "-F2", market, "100", "171"); // 6
        assertThat(postCommand(correctJson(market, market + "-F2", market + "-F2C", "150", "171")).getStatus()).isEqualTo(200); // 7
        appliedOk(cancelRequest(client)); // 8, fans out to the market order
        appliedOk(venueCancel(market)); // 9, ripples to the client order

        String order = ack(createDefaultOrder("100")); // 10 create, 11 ack
        appliedOk(requestReplace(order, "80", "171")); // 12
        appliedOk(venueReplace(order)); // 13
        fillMarket(order + "-F1", order, "80", "171"); // 14

        String due = dueOrder(); // 15 create, 16 ack
        orderExpiryService.expireDue(Instant.now()); // 17
        assertThat(state(due)).isEqualTo(State.EXP);

        for (String orderId : List.of(client, market, order, due)) {
            awaitPublished(orderId);
        }
        List<Line> lines = linesAbout(client, market, order, due);
        assertThat(lines).as(text(lines)).hasSize(17).allSatisfy(line -> {
            assertThat(line.level()).isEqualTo(Level.INFO);
            assertThat(line.logger()).isEqualTo(CommandDispatcher.class.getName());
            assertThat(line.message()).contains(" applied: ");
        });
        assertThat(createLines()).as("creates, lines without an order id included").hasSize(3);
        assertThat(lines).extracting(line -> line.message().substring(0, line.message().indexOf(' '))).containsExactlyInAnyOrder(
                "OrderCreateCmd", "OrderPlaceCmd", "OrderAcceptCmd", "ExecutionCreateCmd", "ExecutionBustCmd", "ExecutionCreateCmd",
                "ExecutionCorrectCmd", "OrderCancelRequestCmd", "OrderCancelCmd",
                "OrderCreateCmd", "OrderAcceptCmd", "OrderReplaceRequestCmd", "OrderReplaceCmd", "ExecutionCreateCmd",
                "OrderCreateCmd", "OrderAcceptCmd", "OrderExpireCmd");
    }

    // --- helpers -------------------------------------------------------------------------------

    private static void assertRefused(Line line, String orderId) {
        assertThat(line.level()).isEqualTo(Level.WARN);
        assertThat(line.message()).startsWith("OrderCancelRequestCmd refused: orderId=" + orderId + " reason=")
                .doesNotEndWith("reason=").doesNotEndWith("reason=-");
        assertThat(line.throwable()).isNull();
    }

    private void assertFault(String orderId) {
        List<Line> lines = linesAbout(orderId);
        assertThat(lines).as(text(lines)).hasSize(1);
        assertThat(lines.getFirst().level()).isEqualTo(Level.ERROR);
        assertThat(lines.getFirst().message()).startsWith("ExecutionCreateCmd failed: orderId=" + orderId + " cause=").contains("a bug");
        // Of any line: the exception handler's would not name the order.
        assertThat(log.lines().stream().filter(line -> line.throwable() != null)).as("the stack trace appears once").hasSize(1);
        assertThat(log.infoAndAbove().stream().filter(line -> line.logger().endsWith("GlobalExceptionHandler"))).isEmpty();
    }

    private static void assertLostRace(Line line, String orderId) {
        assertThat(line.level()).isEqualTo(Level.WARN);
        assertThat(line.message()).startsWith("ExecutionCreateCmd lost to a concurrent command: orderId=" + orderId + " cause=")
                .containsIgnoringCase("lock").doesNotContain("\n");
        assertThat(line.throwable()).isNull();
    }

    private Line onlyLineAbout(String orderId) {
        List<Line> lines = linesAbout(orderId);
        assertThat(lines).as(text(lines)).hasSize(1);
        assertThat(log.infoAndAbove().stream().filter(line -> line.logger().endsWith("GlobalExceptionHandler")))
                .as("the exception handler adds none").isEmpty();
        return lines.getFirst();
    }

    /** The lines at INFO or above about these orders. */
    private List<Line> linesAbout(String... orderIds) {
        return log.infoAndAbove().stream().filter(line -> line.isAbout(orderIds)).toList();
    }

    /** The lines at INFO or above of this thread's creates, whether or not they name an order. */
    private List<Line> createLines() {
        return dispatchLines(Thread.currentThread().getName()).stream()
                .filter(line -> line.isInfoOrAbove() && "OrderCreateCmd".equals(line.mdc().get("commandType"))).toList();
    }

    private void awaitOutcomeLine(String orderId) throws InterruptedException {
        awaitUntil(() -> linesAbout(orderId).stream().anyMatch(line -> line.logger().equals(CommandDispatcher.class.getName())),
                "the outcome line of " + orderId);
    }

    /** Every line one thread logged, of any level. */
    private List<Line> dispatchLines(String thread) {
        return log.lines().stream().filter(line -> line.thread().equals(thread)).toList();
    }

    private static String text(List<Line> lines) {
        return String.join("\n", lines.stream().map(line -> line.level() + " " + line.logger() + " " + line.message()).toList());
    }

    private static String createJson(String clOrdId, String terms) {
        return createJson(clOrdId, terms, "");
    }

    private static String createJson(String clOrdId, String terms, String ids) {
        return "{\"type\":\"OrderCreateCmd\",\"apiVersion\":\"1.0.0\"," + ids + "\"order\":{\"sessionId\":\"SES-LOG\",\"clOrdId\":\"" + clOrdId
                + "\",\"account\":\"ACC-TREE\",\"symbol\":\"AAPL\",\"side\":\"BUY\",\"orderQty\":100,\"timeInForce\":\"DAY\"," + terms + "}}";
    }

    /** A LIVE good-till-date order whose expire time has passed. */
    private String dueOrder() {
        Instant received = Instant.now().minus(Duration.ofDays(3));
        CommandDispatch created = dispatcher.dispatch(new OrderCreateCmd().type("OrderCreateCmd").order(newOrder("100")
                        .timeInForce(TimeInForce.GOOD_TILL_DATE)
                        .expireTime(OffsetDateTime.ofInstant(received.plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC))),
                CommandOrigin.rest(null, received));
        appliedOk(created);
        return ack(created.orderId());
    }

    /** A session outside the pool, holding the order's row lock. */
    private Connection lockOrder(String orderId) throws Exception {
        Connection holder = DriverManager.getConnection(databaseUrl, postgres.getUsername(), postgres.getPassword());
        holder.setAutoCommit(false);
        try (PreparedStatement lock = holder.prepareStatement("select order_id from orders where order_id = ? for update")) {
            lock.setString(1, orderId);
            assertThat(lock.executeQuery().next()).isTrue();
        }
        return holder;
    }
}
