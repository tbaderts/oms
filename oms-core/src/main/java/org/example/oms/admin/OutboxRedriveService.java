package org.example.oms.admin;

import org.example.common.model.cmd.OutboxRedriveResult;
import org.example.oms.admin.RedriveAudit.Kind;
import org.example.oms.admin.RedriveAudit.Outcome;
import org.example.oms.model.OutboxMessage;
import org.example.oms.repository.OutboxRepository;
import org.example.oms.service.OutboxNudge;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Redrives one parked outbox message (SPEC-0099): resets its retry state so that {@code OutboxRelay}
 * publishes it, then the messages held behind it, in order, under the normal error policy. It
 * publishes nothing itself (P-06): it nudges the relay once the reset commits; on a non-leader
 * instance the leader's poll picks the row up. If the cause persists the relay dead-letters and
 * parks it again.
 */
@Service
@Profile("!query")
public class OutboxRedriveService {

    private final OutboxRepository outboxRepository;
    private final OutboxNudge outboxNudge;
    private final RedriveAudit audit;

    public OutboxRedriveService(OutboxRepository outboxRepository, OutboxNudge outboxNudge, RedriveAudit audit) {
        this.outboxRepository = outboxRepository;
        this.outboxNudge = outboxNudge;
        this.audit = audit;
    }

    /**
     * Un-parks message {@code id}.
     *
     * @throws AdminNotFoundException no such message (it may have been published)
     * @throws OutboxNotParkedException the message exists but is not parked
     */
    @Transactional
    public OutboxRedriveResult redrive(long id, String principal) {
        Outcome outcome = Outcome.ERROR;
        String detail = "";
        try {
            OutboxMessage before = outboxRepository.findById(id).orElse(null);
            if (before == null) {
                outcome = Outcome.NOT_FOUND;
                throw notFound(id);
            }
            detail = "orderId=" + before.getOrderId() + " topic=" + before.getTopic()
                    + " deadLetterTopic=" + before.getDeadLetterTopic() + " parkedAt=" + before.getParkedAt();
            if (outboxRepository.unpark(id) == 0) {
                if (!outboxRepository.existsById(id)) {
                    outcome = Outcome.NOT_FOUND;
                    throw notFound(id);
                }
                outcome = Outcome.NOT_PARKED;
                throw new OutboxNotParkedException("Outbox message " + id + " is not parked (pending or held)");
            }
            long heldBehind = outboxRepository.countByTopicAndAggregateIdAndIdGreaterThanAndParkedAtIsNull(
                    before.getTopic(), before.getAggregateId(), id);
            outboxNudge.afterCommit();
            outcome = Outcome.REDRIVEN;
            return OutboxRedriveResult.builder()
                    .outboxId(id)
                    .topic(before.getTopic())
                    .key(before.getAggregateId())
                    .aggregateVersion(before.getAggregateVersion())
                    .heldBehind((int) heldBehind)
                    .build();
        } finally {
            audit(id, outcome, principal, detail);
        }
    }

    /**
     * A successful reset is audited once its transaction has committed (an ERROR if the commit
     * fails), so the audit line never reports a redrive that did not happen. Refusals change nothing
     * and are audited at once.
     */
    private void audit(long id, Outcome outcome, String principal, String detail) {
        String target = "outbox/" + id;
        if (outcome != Outcome.REDRIVEN || !TransactionSynchronizationManager.isSynchronizationActive()) {
            audit.record(Kind.OUTBOX, target, outcome, principal, detail);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                audit.record(Kind.OUTBOX, target, status == STATUS_COMMITTED ? Outcome.REDRIVEN : Outcome.ERROR,
                        principal, status == STATUS_COMMITTED ? detail : detail + " (not committed)");
            }
        });
    }

    private static AdminNotFoundException notFound(long id) {
        return new AdminNotFoundException("No outbox message " + id + " (it may have been published)");
    }
}
