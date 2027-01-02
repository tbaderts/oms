package org.omslab.core.service.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.Execution;
import org.omslab.common.model.cmd.ExecutionBustCmd;
import org.omslab.common.model.cmd.ExecutionCorrectCmd;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.common.model.cmd.ExecutionWhackCmd;
import org.omslab.common.model.cmd.OrdType;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCancelCmd;
import org.omslab.common.model.cmd.OrderCancelRejectCmd;
import org.omslab.common.model.cmd.OrderCancelRequestCmd;
import org.omslab.common.model.cmd.OrderCloseCmd;
import org.omslab.common.model.cmd.OrderExpireCmd;
import org.omslab.common.model.cmd.OrderPlaceCmd;
import org.omslab.common.model.cmd.OrderRejectCmd;
import org.omslab.common.model.cmd.OrderReplaceCmd;
import org.omslab.common.model.cmd.OrderReplaceRequestCmd;
import org.omslab.common.model.cmd.TimeInForce;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** SPEC-0205 AC-3, AC-5, AC-6: which differences make a command with a used commandId another command. */
class CommandContentTest {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private final CommandContent content = new CommandContent(JSON);

    /** Each business field of each type, changed alone. */
    static Stream<Arguments> businessFields() {
        return Stream.of(
                changed("accept order", CommandContentTest::accept, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("reject order", CommandContentTest::reject, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("cancel order", CommandContentTest::cancel, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("cancel request order", CommandContentTest::cancelRequest, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("cancel reject order", CommandContentTest::cancelReject, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("expire order", CommandContentTest::expire, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("close order", CommandContentTest::close, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("replace order", CommandContentTest::replace, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("replace request order", CommandContentTest::replaceRequest, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("replace request quantity", CommandContentTest::replaceRequest, c -> c.setOrderQty(new BigDecimal("60")), "orderQty 50 -> 60"),
                changed("replace request price", CommandContentTest::replaceRequest, c -> c.setPrice(null), "price 170 -> none"),
                changed("place order", CommandContentTest::place, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("place quantity", CommandContentTest::place, c -> c.setOrderQty(new BigDecimal("60")), "orderQty 50 -> 60"),
                changed("place type", CommandContentTest::place, c -> c.setOrdType(OrdType.MARKET), "ordType LIMIT -> MARKET"),
                changed("place price", CommandContentTest::place, c -> c.setPrice(new BigDecimal("171")), "price 170 -> 171"),
                changed("place time in force", CommandContentTest::place, c -> c.setTimeInForce(TimeInForce.DAY), "timeInForce none -> DAY"),
                changed("place destination", CommandContentTest::place, c -> c.setExDestination("XNAS"), "exDestination none -> XNAS"),
                changed("bust order", CommandContentTest::bust, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("bust execution", CommandContentTest::bust, c -> c.setExecutionId("E-2"), "executionId E-1 -> E-2"),
                changed("whack order", CommandContentTest::whack, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("whack execution", CommandContentTest::whack, c -> c.setExecutionId("E-2"), "executionId E-1 -> E-2"),
                changed("correct order", CommandContentTest::correct, c -> c.setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("correct reference", CommandContentTest::correct, c -> c.setExecRefId("E-9"), "execRefId E-1 -> E-9"),
                changed("correct execution", CommandContentTest::correct, c -> c.setExecId("E-9"), "execId E-2 -> E-9"),
                changed("correct quantity", CommandContentTest::correct, c -> c.setLastQty(new BigDecimal("60")), "lastQty 50 -> 60"),
                changed("correct price", CommandContentTest::correct, c -> c.setLastPx(new BigDecimal("170.5")), "lastPx 170 -> 170.5"),
                changed("fill order", CommandContentTest::fill, c -> c.getExecution().setOrderId("O-2"), "orderId O-1 -> O-2"),
                changed("fill execution", CommandContentTest::fill, c -> c.getExecution().setExecId("E-2"), "execId E-1 -> E-2"),
                changed("fill quantity", CommandContentTest::fill, c -> c.getExecution().setLastQty(new BigDecimal("60")), "lastQty 50 -> 60"),
                changed("fill price", CommandContentTest::fill, c -> c.getExecution().setLastPx(null), "lastPx 170 -> none"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("businessFields")
    void aBusinessFieldDiffers(String name, Command stored, Command repeated, String difference) {
        assertThat(content.difference(json(stored), repeated)).contains(difference);
    }

    /** Every type once, and what may differ in a repeat of it. */
    static Stream<Supplier<? extends Command>> everyType() {
        return Stream.of(CommandContentTest::accept, CommandContentTest::reject, CommandContentTest::cancel,
                CommandContentTest::cancelRequest, CommandContentTest::cancelReject, CommandContentTest::expire,
                CommandContentTest::close, CommandContentTest::replace, CommandContentTest::replaceRequest,
                CommandContentTest::place, CommandContentTest::bust, CommandContentTest::whack,
                CommandContentTest::correct, CommandContentTest::fill);
    }

    @ParameterizedTest
    @MethodSource("everyType")
    void theFieldsOfTheHeaderDoNotCount(Supplier<? extends Command> type) {
        Command repeated = type.get();
        repeated.setApiVersion("1.1.0");
        repeated.setCorrelationId("another");
        repeated.setCausationId("4711");
        repeated.setSentAt(OffsetDateTime.parse("2027-01-02T10:00:00Z"));
        repeated.setExpectedOrderVersion(99L);

        assertThat(content.difference(json(type.get()), repeated)).isEmpty();
    }

    @Test
    void aTextOrATimeDoesNotCount() {
        assertThat(content.difference(json(reject()), reject().text("worded differently"))).isEmpty();
        assertThat(content.difference(json(correct()), correct().transactTime(OffsetDateTime.parse("2027-01-02T10:00:00Z")))).isEmpty();
        ExecutionCreateCmd fill = fill();
        fill.getExecution().transactTime(OffsetDateTime.parse("2027-01-02T10:00:00Z")).lastMkt("XNAS").cumQty(BigDecimal.TEN);
        assertThat(content.difference(json(fill()), fill)).isEmpty();
    }

    @Test
    void numbersAreComparedByValue() {
        ExecutionCreateCmd fill = fill();
        fill.getExecution().lastQty(new BigDecimal("50.00000000")).lastPx(new BigDecimal("170.00000000"));
        assertThat(content.difference(json(fill()), fill)).isEmpty();
        assertThat(content.difference(json(fill), fill())).isEmpty();
        assertThat(content.difference(json(place()), place().orderQty(new BigDecimal("50.0")))).isEmpty();
    }

    @Test
    void anExplicitNullIsTheSameAsAMissingField() {
        String stored = "{\"type\":\"OrderReplaceRequestCmd\",\"orderId\":\"O-1\",\"orderQty\":50,\"price\":null}";

        assertThat(content.difference(stored, replaceRequest().price(null))).isEmpty();
    }

    @Test
    void anotherTypeNamesOnlyTheTypes() {
        assertThat(content.difference(json(cancelRequest()), cancel().orderId("O-2")))
                .contains("type OrderCancelRequestCmd -> OrderCancelCmd");
    }

    @Test
    void everyDifferenceIsNamed() {
        assertThat(content.difference(json(place()), place().orderQty(new BigDecimal("60")).price(new BigDecimal("171"))))
                .contains("orderQty 50 -> 60, price 170 -> 171");
    }

    /** What cannot be compared counts as the repeat it was taken for before, and says so. */
    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "not json", "{\"orderId\":\"O-1\"}"})
    void anUnreadableStoredCommandCountsAsTheSame(String stored) {
        Logger logger = (Logger) LoggerFactory.getLogger(CommandContent.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        try {
            assertThat(content.difference(stored, accept())).isEmpty();
        } finally {
            logger.detachAppender(logs);
        }
        assertThat(logs.list).singleElement().satisfies(line -> {
            assertThat(line.getLevel()).isEqualTo(Level.WARN);
            assertThat(line.getFormattedMessage()).contains("C-1");
        });
    }

    // --- helpers -------------------------------------------------------------------------------

    private static <C extends Command> Arguments changed(
            String name, Supplier<C> command, Consumer<C> change, String difference) {
        C repeated = command.get();
        change.accept(repeated);
        return Arguments.of(name, command.get(), repeated, difference);
    }

    private static String json(Command command) {
        return JSON.writerFor(Command.class).writeValueAsString(command);
    }

    private static <C extends Command> C named(C command) {
        command.setType(command.getClass().getSimpleName());
        command.setCommandId("C-1");
        return command;
    }

    private static OrderAcceptCmd accept() {
        return named(new OrderAcceptCmd().orderId("O-1"));
    }

    private static OrderRejectCmd reject() {
        return named(new OrderRejectCmd().orderId("O-1").text("no"));
    }

    private static OrderCancelCmd cancel() {
        return named(new OrderCancelCmd().orderId("O-1"));
    }

    private static OrderCancelRequestCmd cancelRequest() {
        return named(new OrderCancelRequestCmd().orderId("O-1"));
    }

    private static OrderCancelRejectCmd cancelReject() {
        return named(new OrderCancelRejectCmd().orderId("O-1"));
    }

    private static OrderExpireCmd expire() {
        return named(new OrderExpireCmd().orderId("O-1"));
    }

    private static OrderCloseCmd close() {
        return named(new OrderCloseCmd().orderId("O-1"));
    }

    private static OrderReplaceCmd replace() {
        return named(new OrderReplaceCmd().orderId("O-1"));
    }

    private static OrderReplaceRequestCmd replaceRequest() {
        return named(new OrderReplaceRequestCmd().orderId("O-1").orderQty(new BigDecimal("50")).price(new BigDecimal("170")));
    }

    private static OrderPlaceCmd place() {
        return named(new OrderPlaceCmd().orderId("O-1").orderQty(new BigDecimal("50")).ordType(OrdType.LIMIT)
                .price(new BigDecimal("170")));
    }

    private static ExecutionBustCmd bust() {
        return named(new ExecutionBustCmd().orderId("O-1").executionId("E-1"));
    }

    private static ExecutionWhackCmd whack() {
        return named(new ExecutionWhackCmd().orderId("O-1").executionId("E-1"));
    }

    private static ExecutionCorrectCmd correct() {
        return named(new ExecutionCorrectCmd().orderId("O-1").execRefId("E-1").execId("E-2")
                .lastQty(new BigDecimal("50")).lastPx(new BigDecimal("170")));
    }

    private static ExecutionCreateCmd fill() {
        return named(new ExecutionCreateCmd().execution(new Execution().orderId("O-1").execId("E-1").symbol("AAPL")
                .lastQty(new BigDecimal("50")).lastPx(new BigDecimal("170"))));
    }
}
