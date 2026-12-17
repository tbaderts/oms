package org.example.oms.service.command;

import static org.mockito.Mockito.mock;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * A transaction manager for unit tests that build a real {@link CommandDispatcher} over mocks: it
 * hands out a status and does nothing when the transaction ends (SPEC-0137).
 */
public final class NoTransactions {

    private NoTransactions() {
    }

    public static PlatformTransactionManager manager() {
        return mock(PlatformTransactionManager.class,
                invocation -> "getTransaction".equals(invocation.getMethod().getName()) ? new SimpleTransactionStatus() : null);
    }
}
