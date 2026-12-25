package org.example.oms.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;

import org.example.common.model.cmd.OutboxRedriveResult;
import org.example.oms.admin.RedriveAudit.Kind;
import org.example.oms.admin.RedriveAudit.Outcome;
import org.example.oms.model.OutboxMessage;
import org.example.oms.repository.OutboxRepository;
import org.example.oms.service.OutboxNudge;
import org.example.oms.service.command.NoTransactions;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;

/** SPEC-0099 AC-2, AC-7: the outbox redrive's refusals change nothing, and every call is audited once. */
class OutboxRedriveServiceTest {

    private final OutboxRepository repository = mock(OutboxRepository.class);
    private final OutboxNudge nudge = mock(OutboxNudge.class);
    private final RedriveAudit audit = mock(RedriveAudit.class);
    private final PlatformTransactionManager transactions = NoTransactions.manager();
    private final OutboxRedriveService service = new OutboxRedriveService(repository, nudge, audit, transactions);

    private static OutboxMessage parked(long id) {
        return OutboxMessage.builder()
                .id(id).topic("orders").aggregateId("O-1").orderId("O-1").aggregateVersion(2)
                .parkedAt(Instant.parse("2026-12-06T08:00:00Z")).deadLetterTopic("orders.oms-core.DLT")
                .build();
    }

    @Test
    void unknownIdIsNotFound() {
        when(repository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.redrive(9L, "ops-1")).isInstanceOf(AdminNotFoundException.class);

        verify(repository, never()).unpark(any(Long.class));
        verify(nudge, never()).afterCommit();
        verify(audit).record(Kind.OUTBOX, "outbox/9", Outcome.NOT_FOUND, "ops-1", "", null);
    }

    @Test
    void pendingRowIsConflictAndUnchanged() {
        OutboxMessage pending = OutboxMessage.builder().id(5L).topic("orders").aggregateId("O-1").build();
        when(repository.findById(5L)).thenReturn(Optional.of(pending));
        when(repository.unpark(5L)).thenReturn(0);
        when(repository.existsById(5L)).thenReturn(true);

        assertThatThrownBy(() -> service.redrive(5L, "ops-1")).isInstanceOf(OutboxNotParkedException.class);

        verify(nudge, never()).afterCommit();
        verify(audit).record(eq(Kind.OUTBOX), eq("outbox/5"), eq(Outcome.NOT_PARKED), eq("ops-1"), anyString(), any());
    }

    @Test
    void parkedRowIsUnparkedNudgedAndCountsHeldBehind() {
        when(repository.findById(7L)).thenReturn(Optional.of(parked(7L)));
        when(repository.unpark(7L)).thenReturn(1);
        when(repository.countByTopicAndAggregateIdAndIdGreaterThanAndParkedAtIsNull("orders", "O-1", 7L))
                .thenReturn(2L);

        OutboxRedriveResult result = service.redrive(7L, "ops-1");

        assertThat(result.getOutboxId()).isEqualTo(7L);
        assertThat(result.getTopic()).isEqualTo("orders");
        assertThat(result.getKey()).isEqualTo("O-1");
        assertThat(result.getAggregateVersion()).isEqualTo(2L);
        assertThat(result.getHeldBehind()).isEqualTo(2);
        verify(nudge).afterCommit();
        verify(audit).record(eq(Kind.OUTBOX), eq("outbox/7"), eq(Outcome.REDRIVEN), eq("ops-1"),
                contains("orders.oms-core.DLT"), eq("O-1"));
    }

    /** Every call is audited once its transaction has ended: REDRIVEN on commit, ERROR when the commit fails. */
    @Test
    void successIsAuditedAfterCommitOrAsErrorWhenTheCommitFails() {
        when(repository.findById(7L)).thenReturn(Optional.of(parked(7L)));
        when(repository.unpark(7L)).thenReturn(1);

        service.redrive(7L, "ops-1");

        InOrder order = inOrder(transactions, audit);
        order.verify(transactions).commit(any());
        order.verify(audit).record(eq(Kind.OUTBOX), eq("outbox/7"), eq(Outcome.REDRIVEN), eq("ops-1"), anyString(), eq("O-1"));

        doThrow(new TransactionSystemException("commit failed")).when(transactions).commit(any());
        assertThatThrownBy(() -> service.redrive(7L, "ops-1")).isInstanceOf(TransactionSystemException.class);

        verify(audit).record(eq(Kind.OUTBOX), eq("outbox/7"), eq(Outcome.ERROR), eq("ops-1"), contains("not committed"), eq("O-1"));
        verify(audit, times(2)).record(any(), anyString(), any(), anyString(), anyString(), any());
    }

    /** A refusal is audited after its rollback, not inside the transaction. */
    @Test
    void aRefusalIsAuditedAfterTheRollback() {
        when(repository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.redrive(9L, "ops-1")).isInstanceOf(AdminNotFoundException.class);

        InOrder order = inOrder(transactions, audit);
        order.verify(transactions).rollback(any());
        order.verify(audit).record(any(), anyString(), eq(Outcome.NOT_FOUND), anyString(), anyString(), any());
    }

    /** SPEC-0146 AC-8: the audit row can be found by the order the message is about, not by its Kafka key. */
    @Test
    void aRedrivenRowIsAuditedWithItsOrder() {
        when(repository.findById(8L)).thenReturn(Optional.of(OutboxMessage.builder()
                .id(8L).topic("orders").aggregateId("ROOT-1").orderId("MKT-1").aggregateVersion(2).build()));
        when(repository.unpark(8L)).thenReturn(1);

        service.redrive(8L, "ops-1");

        verify(audit).record(eq(Kind.OUTBOX), eq("outbox/8"), eq(Outcome.REDRIVEN), eq("ops-1"), anyString(), eq("MKT-1"));
    }

    @Test
    void auditedOncePerOutcome() {
        when(repository.findById(3L)).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.redrive(3L, "ops-1")).isInstanceOf(IllegalStateException.class);
        verify(audit, times(1)).record(eq(Kind.OUTBOX), eq("outbox/3"), eq(Outcome.ERROR), eq("ops-1"), anyString(), any());

        when(repository.findById(4L)).thenReturn(Optional.of(parked(4L)));
        when(repository.unpark(4L)).thenReturn(1);
        service.redrive(4L, "ops-1");
        verify(audit, times(1)).record(eq(Kind.OUTBOX), eq("outbox/4"), any(), eq("ops-1"), anyString(), any());
    }
}
