package org.example.oms.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.example.common.model.Order;
import org.example.common.model.State;
import org.example.oms.model.Event;
import org.example.oms.model.OrderEvent;
import org.example.oms.model.OrderSnapshots;
import org.example.oms.repository.ExecutionRepository;
import org.example.oms.repository.OrderEventRepository;
import org.example.oms.service.eventlog.OrderSnapshotCodec;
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
     * SPEC-0027 AC-6, now through the upcasting codec (SPEC-0111 AC-2): the replayed order's version
     * is the event's. A v1 snapshot written before the order version and the event version were
     * unified carries Hibernate's old counter instead; the v1 → v2 step corrects it on read.
     */
    @Test
    void replayAtDecodesThroughTheCodec() {
        String legacySnapshot = OrderSnapshots.json(Order.builder().orderId("ORD-1").state(State.LIVE).txNr(17L).build());
        when(orderEventRepository.findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc("ORD-1", Long.MAX_VALUE))
                .thenReturn(Optional.of(OrderEvent.builder()
                        .orderId("ORD-1")
                        .version(2L)
                        .event(Event.ACK)
                        .orderSnapshot(legacySnapshot)
                        .schemaVersion(null)
                        .build()));

        Order replayed = orderReplayService.replay("ORD-1").orElseThrow();

        assertEquals(2L, replayed.getTxNr());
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
                        .orderSnapshot(OrderSnapshots.json(Order.builder().orderId("ORD-1").state(State.LIVE).txNr(3L).build()))
                        .schemaVersion(2)
                        .build()));

        assertEquals(3L, orderReplayService.replayAt("ORD-1", 3L).orElseThrow().getTxNr());
    }

    /** An event that stored no snapshot replays to nothing. */
    @Test
    void replayAtWithoutASnapshotIsEmpty() {
        when(orderEventRepository.findFirstByOrderIdAndVersionLessThanEqualOrderByVersionDesc("ORD-1", Long.MAX_VALUE))
                .thenReturn(Optional.of(OrderEvent.builder().orderId("ORD-1").version(1L).event(Event.NEW_ORDER).build()));

        assertTrue(orderReplayService.replay("ORD-1").isEmpty());
    }
}
