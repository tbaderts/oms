package org.omslab.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.omslab.common.model.Order;
import org.omslab.common.model.State;
import org.omslab.core.model.Event;
import org.omslab.core.model.OrderEvent;
import org.omslab.core.model.OrderSnapshots;
import org.omslab.core.repository.ExecutionRepository;
import org.omslab.core.repository.OrderEventRepository;
import org.omslab.core.service.eventlog.OrderSnapshotCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OrderReplayServiceTest {

    @Mock private OrderEventRepository orderEventRepository;
    @Mock private ExecutionRepository executionRepository;
    private OrderReplayService orderReplayService;

    @BeforeEach
    void setUp() {
        orderReplayService = new OrderReplayService(orderEventRepository, executionRepository, new OrderSnapshotCodec());
    }

    /**
     * Replay reads the snapshot through the codec (SPEC-0111 AC-2): a row without a schema version is
     * version 1.
     */
    @Test
    void replayAtDecodesThroughTheCodec() {
        String snapshot = OrderSnapshots.json(Order.builder().orderId("ORD-1").state(State.LIVE).version(2L).build());
        when(orderEventRepository.findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc("ORD-1", Long.MAX_VALUE))
                .thenReturn(Optional.of(OrderEvent.builder()
                        .orderId("ORD-1")
                        .version(2L)
                        .event(Event.ACK)
                        .orderSnapshot(snapshot)
                        .schemaVersion(null)
                        .build()));

        Order replayed = orderReplayService.replay("ORD-1").orElseThrow();

        assertEquals(2L, replayed.getVersion());
        assertEquals(State.LIVE, replayed.getState());
    }

    /** A current row is read as stored. */
    @Test
    void replayAtReadsACurrentRowAsStored() {
        when(orderEventRepository.findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc("ORD-1", 3L))
                .thenReturn(Optional.of(OrderEvent.builder()
                        .orderId("ORD-1")
                        .version(3L)
                        .event(Event.ACK)
                        .orderSnapshot(OrderSnapshots.json(Order.builder().orderId("ORD-1").state(State.LIVE).version(3L).build()))
                        .schemaVersion(1)
                        .build()));

        assertEquals(3L, orderReplayService.replayAt("ORD-1", 3L).orElseThrow().getVersion());
    }

    /** SPEC-0143: a filled order whose snapshot has no notional gets it from the executions; no other order asks. */
    @Test
    void completesASnapshotFromBeforeTheNotional() {
        when(orderEventRepository.findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc("ORD-1", 7L))
                .thenReturn(Optional.of(OrderEvent.builder().orderId("ORD-1").version(5L).event(Event.PARTIAL_FILL).schemaVersion(1)
                        .orderSnapshot("{\"orderId\":\"ORD-1\",\"version\":5,\"cumQty\":100}").build()));
        when(executionRepository.notionalInForceAt("ORD-1", 5L)).thenReturn(new java.math.BigDecimal("1000"));

        assertEquals(0, new java.math.BigDecimal("1000").compareTo(orderReplayService.replayAt("ORD-1", 7L).orElseThrow().getNotional()));
    }

    /** An event that stored no snapshot replays to nothing. */
    @Test
    void replayAtWithoutASnapshotIsEmpty() {
        when(orderEventRepository.findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc("ORD-1", Long.MAX_VALUE))
                .thenReturn(Optional.of(OrderEvent.builder().orderId("ORD-1").version(1L).event(Event.NEW_ORDER).build()));

        assertTrue(orderReplayService.replay("ORD-1").isEmpty());
    }
}
