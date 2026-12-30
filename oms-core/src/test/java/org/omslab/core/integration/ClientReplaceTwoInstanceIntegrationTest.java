package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.CancelState;
import org.omslab.common.model.Order;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.Leg;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCancelRejectCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.common.model.cmd.OrderReplaceCmd;
import org.omslab.common.model.cmd.OrderReplaceRequestCmd;
import org.omslab.core.model.Event;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

/**
 * SPEC-0188: a client order's pending replace is decided the same way when another instance handled the
 * request than the one that handles the venue's answer.
 *
 * <p>Each instance draws event ids from a block of its own, so the later answer can have the lower id.
 * The tests make that happen, and check that it did before they check the outcome.
 */
class ClientReplaceTwoInstanceIntegrationTest extends AbstractOrderTreeIntegrationTest {

    private static ConfigurableApplicationContext second;

    @Autowired Environment environment;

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

    /** AC-1. */
    @Test
    void refusalWithLowerEventIdKeepsClientPrice() {
        String client = replaceAnsweredWithLowerEventId(
                market -> new OrderCancelRejectCmd().type("OrderCancelRejectCmd").orderId(market).text("Too late to replace"),
                Event.REPLACE_REJ);

        Order c = order(client);
        assertEquals(0, new BigDecimal("170").compareTo(c.getPrice()), "the client order keeps its price, not " + c.getPrice());
        assertNull(c.getPendingPrice());
        assertEquals(CancelState.REJ, c.getCancelState());
        assertEquals(Event.REPLACE_REJ, lastEvent(client).getEvent());
    }

    /** AC-2. */
    @Test
    void confirmationOnTheOtherInstanceAppliesClientPrice() {
        String client = replaceAnsweredWithLowerEventId(
                market -> new OrderReplaceCmd().type("OrderReplaceCmd").orderId(market), Event.REPLACE);

        Order c = order(client);
        assertEquals(0, new BigDecimal("171").compareTo(c.getPrice()), "the client order takes the new price, not " + c.getPrice());
        assertNull(c.getPendingPrice());
        assertNull(c.getCancelState());
        assertEquals(Event.REPLACE, lastEvent(client).getEvent());
    }

    /**
     * A client order at 170 with one LIVE market order, asked for 171 through one instance and answered
     * through the other, where the market order's answer has a lower event id than the client's request.
     * The answering instance may start a new, higher block in between; then it is set up again.
     *
     * @return the client order's id
     */
    private String replaceAnsweredWithLowerEventId(Function<String, Command> answer, Event answerEvent) {
        CommandDispatcher other = second.getBean(CommandDispatcher.class);
        long requestId = 0;
        long answerId = 0;
        for (int attempt = 1; attempt <= 3; attempt++) {
            boolean otherIsHigher = nextEventId(other) > nextEventId(dispatcher);
            CommandDispatcher higher = otherIsHigher ? other : dispatcher;
            CommandDispatcher lower = otherIsHigher ? dispatcher : other;

            String client = createClient(lower);
            String market = applied(lower, placeCmd(client, "400")).resultId();
            applied(lower, new OrderAcceptCmd().type("OrderAcceptCmd").orderId(market));

            applied(higher, new OrderReplaceRequestCmd().type("OrderReplaceRequestCmd").orderId(client).price(new BigDecimal("171")));
            assertEquals(CancelState.PMOD, order(client).getCancelState());
            requestId = eventId(client, Event.REPLACE_REQUEST);

            applied(lower, answer.apply(market));
            answerId = eventId(market, answerEvent);
            if (answerId < requestId) {
                return client;
            }
        }
        throw new AssertionError("the answer's event id " + answerId + " is not below the request's " + requestId);
    }

    /** The id of an event that this instance has just written, for a client order of its own. */
    private long nextEventId(CommandDispatcher instance) {
        return lastEvent(createClient(instance)).getId();
    }

    private static String createClient(CommandDispatcher instance) {
        return applied(instance, new OrderCreateCmd().type("OrderCreateCmd").order(newOrder("1000").leg(Leg.CLI))).orderId();
    }

    private long eventId(String orderId, Event event) {
        return events(orderId).stream().filter(e -> e.getEvent() == event).findFirst().orElseThrow().getId();
    }

    private static CommandDispatch.Applied applied(CommandDispatcher instance, Command command) {
        CommandDispatch outcome = instance.dispatch(command, CommandOrigin.rest(null, Instant.now()));
        appliedOk(outcome);
        return (CommandDispatch.Applied) outcome;
    }
}
