package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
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
 * <p>Each case runs in both directions. When instances still drew event ids in blocks, the later answer could
 * have the lower id in one of them; since SPEC-0190 ids follow the commits, and no decision reads them
 * ({@code EventOrderArchitectureTest}).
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
    void refusalOnTheOtherInstanceKeepsClientPrice() {
        for (String client : replacesAnsweredByTheOtherInstance(market ->
                new OrderCancelRejectCmd().type("OrderCancelRejectCmd").orderId(market).text("Too late to replace"))) {
            Order c = order(client);
            assertEquals(0, new BigDecimal("170").compareTo(c.getPrice()), "the client order keeps its price, not " + c.getPrice());
            assertNull(c.getPendingPrice());
            assertEquals(CancelState.REJ, c.getCancelState());
            assertEquals(Event.REPLACE_REJ, lastEvent(client).getEvent());
        }
    }

    /** AC-2. */
    @Test
    void confirmationOnTheOtherInstanceAppliesClientPrice() {
        for (String client : replacesAnsweredByTheOtherInstance(
                market -> new OrderReplaceCmd().type("OrderReplaceCmd").orderId(market))) {
            Order c = order(client);
            assertEquals(0, new BigDecimal("171").compareTo(c.getPrice()), "the client order takes the new price, not " + c.getPrice());
            assertNull(c.getPendingPrice());
            assertNull(c.getCancelState());
            assertEquals(Event.REPLACE, lastEvent(client).getEvent());
        }
    }

    /**
     * Two client orders at 170 with one LIVE market order each, asked for 171 through one instance and
     * answered through the other: one order in each direction.
     *
     * @return the client orders' ids
     */
    private List<String> replacesAnsweredByTheOtherInstance(Function<String, Command> answer) {
        CommandDispatcher other = second.getBean(CommandDispatcher.class);
        return List.of(replace(dispatcher, other, answer), replace(other, dispatcher, answer));
    }

    private String replace(CommandDispatcher requesting, CommandDispatcher answering, Function<String, Command> answer) {
        String client = createClient(answering);
        String market = applied(answering, placeCmd(client, "400")).resultId();
        applied(answering, new OrderAcceptCmd().type("OrderAcceptCmd").orderId(market));

        applied(requesting, new OrderReplaceRequestCmd().type("OrderReplaceRequestCmd").orderId(client).price(new BigDecimal("171")));
        assertEquals(CancelState.PMOD, order(client).getCancelState());
        applied(answering, answer.apply(market));
        return client;
    }

    private static String createClient(CommandDispatcher instance) {
        return applied(instance, new OrderCreateCmd().type("OrderCreateCmd").order(newOrder("1000").leg(Leg.CLI))).orderId();
    }

    private static CommandDispatch.Applied applied(CommandDispatcher instance, Command command) {
        CommandDispatch outcome = instance.dispatch(command, CommandOrigin.rest(null, Instant.now()));
        appliedOk(outcome);
        return (CommandDispatch.Applied) outcome;
    }
}
