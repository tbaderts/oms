package org.omslab.core.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.LongStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.omslab.common.model.cmd.Command;
import org.omslab.common.model.cmd.Execution;
import org.omslab.common.model.cmd.ExecutionCreateCmd;
import org.omslab.common.model.cmd.Leg;
import org.omslab.common.model.cmd.OrderAcceptCmd;
import org.omslab.common.model.cmd.OrderCreateCmd;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.service.command.CommandDispatch;
import org.omslab.core.service.command.CommandDispatcher;
import org.omslab.core.service.command.CommandOrigin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * SPEC-0048 AC-7: every {@link OrderVersionIntegrationTest} scenario holds with a second instance
 * running on the same database and broker, consuming the same command topic.
 *
 * <p>Commands are split between the instances by partition, so a failed attempt may be counted by
 * either; {@link #failedFills} sums both.
 */
class OrderVersionTwoInstanceIntegrationTest extends OrderVersionIntegrationTest {

    private static ConfigurableApplicationContext second;

    @Autowired Environment environment;
    @Autowired CommandDispatcher dispatcher;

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

    /**
     * SPEC-0190 AC-3: each event of an order tree has a higher id than every event committed before it,
     * whichever instance wrote it. With ids drawn in blocks, the second instance's would be far apart.
     */
    @Test
    void eventIdsFollowCommitOrder() {
        CommandDispatcher other = second.getBean(CommandDispatcher.class);
        String client = applied(dispatcher, new OrderCreateCmd().type("OrderCreateCmd")
                .order(AbstractOrderTreeIntegrationTest.newOrder("1000").leg(Leg.CLI))).orderId();
        long highest = assertNewEventsAbove(0, client);
        String market = applied(other, AbstractOrderTreeIntegrationTest.placeCmd(client, "500")
                .commandId(UUID.randomUUID().toString())).resultId();
        highest = assertNewEventsAbove(highest, client, market);
        applied(dispatcher, new OrderAcceptCmd().type("OrderAcceptCmd").orderId(market));
        highest = assertNewEventsAbove(highest, client, market);
        for (int i = 1; i <= 6; i++) {
            applied(i % 2 == 0 ? dispatcher : other, new ExecutionCreateCmd().type("ExecutionCreateCmd")
                    .commandId(UUID.randomUUID().toString())
                    .execution(new Execution().symbol("AAPL").execId(market + "-F" + i).orderId(market)
                            .lastQty(BigDecimal.TEN).lastPx(new BigDecimal("170")).execType("F")));
            highest = assertNewEventsAbove(highest, client, market);
        }

        for (String orderId : List.of(client, market)) {
            List<OrderEvent> events = orderEventRepository.findByOrderIdOrderByVersionAsc(orderId);
            assertEquals(LongStream.rangeClosed(1, 8).boxed().toList(), events.stream().map(OrderEvent::getVersion).toList(), orderId);
            assertEquals(events.stream().map(OrderEvent::getId).sorted().toList(), events.stream().map(OrderEvent::getId).toList(), orderId);
        }
        assertEquals(16, seen.size());
    }

    private final Set<Long> seen = new HashSet<>();

    /** The events written since the last call all have an id above {@code highest}; returns the new highest. */
    private long assertNewEventsAbove(long highest, String... orderIds) {
        List<Long> written = Arrays.stream(orderIds)
                .flatMap(id -> orderEventRepository.findByOrderIdOrderByVersionAsc(id).stream())
                .map(OrderEvent::getId).filter(seen::add).toList();
        assertFalse(written.isEmpty());
        written.forEach(id -> assertTrue(id > highest, id + " was committed after " + highest));
        return Collections.max(written);
    }

    private static CommandDispatch.Applied applied(CommandDispatcher instance, Command command) {
        CommandDispatch outcome = instance.dispatch(command, CommandOrigin.rest(null, Instant.now()));
        AbstractOrderTreeIntegrationTest.appliedOk(outcome);
        return (CommandDispatch.Applied) outcome;
    }

    @Override
    protected double failedFills() {
        return super.failedFills() + failed(second.getBean(MeterRegistry.class));
    }

    private static double failed(MeterRegistry registry) {
        var counter = registry.find("oms.commands.consumed").tag("type", "ExecutionCreateCmd").tag("outcome", "failed").counter();
        return counter == null ? 0 : counter.count();
    }
}
