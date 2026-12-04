package org.example.oms.service.endofday;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.example.common.model.TimeInForce;
import org.example.common.model.cmd.Command;
import org.example.common.model.cmd.OrderExpireCmd;
import org.example.oms.repository.OrderRepository;
import org.example.oms.repository.OrderRepository.DueOrder;
import org.example.oms.service.command.CommandDispatch;
import org.example.oms.service.command.CommandDispatcher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** SPEC-0093 AC-1, AC-5, AC-9: an expiry's text says why the order expired. */
class OrderExpiryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T22:00:00Z");
    private static final Instant GTD_EXPIRY = Instant.parse("2026-12-02T15:30:00Z");

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final CommandDispatcher dispatcher = mock(CommandDispatcher.class);
    private final OrderExpiryService expiry = new OrderExpiryService(orderRepository, dispatcher, new SimpleMeterRegistry());

    private static final List<DueOrder> DUE = List.of(
            new DueOrder("GTC", TimeInForce.GOOD_TILL_CANCEL, null),
            new DueOrder("NULL-DAY", TimeInForce.DAY, null),
            new DueOrder("NULL-NONE", null, null),
            new DueOrder("GTD", TimeInForce.GOOD_TILL_DATE, GTD_EXPIRY),
            new DueOrder("DAY", TimeInForce.DAY, NOW));

    private Map<String, String> textsOf(Runnable run) {
        when(orderRepository.findDue(any(), eq(NOW))).thenReturn(DUE);
        when(dispatcher.dispatch(any(), any())).thenReturn(new CommandDispatch.Applied("O", "O", 2L, "applied", false));
        run.run();
        ArgumentCaptor<Command> commands = ArgumentCaptor.forClass(Command.class);
        verify(dispatcher, times(DUE.size())).dispatch(commands.capture(), any());
        return commands.getAllValues().stream().map(OrderExpireCmd.class::cast)
                .collect(Collectors.toMap(OrderExpireCmd::getOrderId, OrderExpireCmd::getText));
    }

    @Test
    void reasonTexts() {
        Map<String, String> poll = textsOf(() -> expiry.expireDue(NOW));
        assertEquals("GOOD_TILL_CANCEL order expired: time in force no longer supported", poll.get("GTC"));
        assertEquals("DAY order expired: no expire time", poll.get("NULL-DAY"));
        assertEquals("DAY order expired: no expire time", poll.get("NULL-NONE"), "no time in force is DAY");
        assertEquals("GOOD_TILL_DATE order expired: expire time 2026-12-02T15:30:00Z reached", poll.get("GTD"));
        assertEquals("DAY order expired: expire time 2026-12-02T22:00:00Z reached", poll.get("DAY"));
    }

    @Test
    void endOfDayReasonTexts() {
        Map<String, String> eod = textsOf(() -> expiry.expireAtEndOfDay(NOW));
        assertEquals("GOOD_TILL_CANCEL order expired: time in force no longer supported", eod.get("GTC"));
        assertEquals("DAY order expired: no expire time", eod.get("NULL-DAY"));
        assertEquals("GOOD_TILL_DATE order expired at end of day", eod.get("GTD"));
        assertEquals("DAY order expired at end of day", eod.get("DAY"));
    }
}
