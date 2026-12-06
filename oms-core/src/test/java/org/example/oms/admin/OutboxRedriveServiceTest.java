package org.example.oms.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** SPEC-0099 AC-2, AC-7: the outbox redrive's refusals change nothing, and every call is audited once. */
class OutboxRedriveServiceTest {

    private final OutboxRepository repository = mock(OutboxRepository.class);
    private final OutboxNudge nudge = mock(OutboxNudge.class);
    private final RedriveAudit audit = mock(RedriveAudit.class);
    private final OutboxRedriveService service = new OutboxRedriveService(repository, nudge, audit);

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
        verify(audit).record(Kind.OUTBOX, "outbox/9", Outcome.NOT_FOUND, "ops-1", "");
    }

    @Test
    void pendingRowIsConflictAndUnchanged() {
        OutboxMessage pending = OutboxMessage.builder().id(5L).topic("orders").aggregateId("O-1").build();
        when(repository.findById(5L)).thenReturn(Optional.of(pending));
        when(repository.unpark(5L)).thenReturn(0);
        when(repository.existsById(5L)).thenReturn(true);

        assertThatThrownBy(() -> service.redrive(5L, "ops-1")).isInstanceOf(OutboxNotParkedException.class);

        verify(nudge, never()).afterCommit();
        verify(audit).record(eq(Kind.OUTBOX), eq("outbox/5"), eq(Outcome.NOT_PARKED), eq("ops-1"), anyString());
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
                org.mockito.ArgumentMatchers.contains("orders.oms-core.DLT"));
    }

    /** A successful redrive is audited once its transaction completes: REDRIVEN on commit, ERROR on rollback. */
    @Test
    void successIsAuditedAfterCommitOrAsErrorOnRollback() {
        for (int status : new int[] {TransactionSynchronization.STATUS_COMMITTED, TransactionSynchronization.STATUS_ROLLED_BACK}) {
            org.mockito.Mockito.reset(audit);
            when(repository.findById(7L)).thenReturn(Optional.of(parked(7L)));
            when(repository.unpark(7L)).thenReturn(1);
            TransactionSynchronizationManager.initSynchronization();
            try {
                service.redrive(7L, "ops-1");
                verify(audit, never()).record(any(), anyString(), any(), anyString(), anyString());
                for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                    synchronization.afterCompletion(status);
                }
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
            }
            Outcome expected = status == TransactionSynchronization.STATUS_COMMITTED ? Outcome.REDRIVEN : Outcome.ERROR;
            verify(audit, times(1)).record(any(), anyString(), any(), anyString(), anyString());
            verify(audit).record(eq(Kind.OUTBOX), eq("outbox/7"), eq(expected), eq("ops-1"), anyString());
        }
    }

    @Test
    void auditedOncePerOutcome() {
        when(repository.findById(3L)).thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> service.redrive(3L, "ops-1")).isInstanceOf(IllegalStateException.class);
        verify(audit, times(1)).record(eq(Kind.OUTBOX), eq("outbox/3"), eq(Outcome.ERROR), eq("ops-1"), anyString());

        when(repository.findById(4L)).thenReturn(Optional.of(parked(4L)));
        when(repository.unpark(4L)).thenReturn(1);
        service.redrive(4L, "ops-1");
        verify(audit, times(1)).record(eq(Kind.OUTBOX), eq("outbox/4"), any(), eq("ops-1"), anyString());
    }
}
