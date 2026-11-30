package org.example.oms.service.tree;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.example.common.model.Order;
import org.example.oms.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** SPEC-0022 AC-10: every command that changes a tree member locks the tree's root first. */
class TreeLockTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final TreeLock lock = new TreeLock(orders);

    private final Order client = Order.builder().orderId("C").rootOrderId("C").build();
    private final Order market = Order.builder().orderId("M").parentOrderId("C").rootOrderId("C").build();

    @Test
    void locksTheRootBeforeTheMember() {
        when(orders.findRootOrderIdByOrderId("M")).thenReturn(Optional.of("C"));
        when(orders.findLockedByOrderId("C")).thenReturn(Optional.of(client));
        when(orders.findLockedByOrderId("M")).thenReturn(Optional.of(market));

        TreeLock.Locked locked = lock.lock("M").orElseThrow();

        assertSame(market, locked.member());
        assertSame(client, locked.root());
        InOrder order = inOrder(orders);
        order.verify(orders).findLockedByOrderId("C");
        order.verify(orders).findLockedByOrderId("M");
    }

    @Test
    void aRootIsLockedOnce() {
        when(orders.findRootOrderIdByOrderId("C")).thenReturn(Optional.of("C"));
        when(orders.findLockedByOrderId("C")).thenReturn(Optional.of(client));

        TreeLock.Locked locked = lock.lock("C").orElseThrow();

        assertSame(client, locked.member());
        assertSame(client, locked.root());
        verify(orders, times(1)).findLockedByOrderId("C");
    }

    @Test
    void anUnknownOrderLocksNothing() {
        when(orders.findRootOrderIdByOrderId("X")).thenReturn(Optional.empty());

        assertTrue(lock.lock("X").isEmpty());
        verify(orders, never()).findLockedByOrderId("X");
    }

    @Test
    void anOrderWhoseRootIsGoneIsStillLocked() {
        // An archived root (SPEC-0052) leaves nothing to lock but the member itself.
        when(orders.findRootOrderIdByOrderId("M")).thenReturn(Optional.of("C"));
        when(orders.findLockedByOrderId("C")).thenReturn(Optional.empty());
        when(orders.findLockedByOrderId("M")).thenReturn(Optional.of(market));

        TreeLock.Locked locked = lock.lock("M").orElseThrow();

        assertSame(market, locked.member());
        assertEquals(null, locked.root());
    }
}
