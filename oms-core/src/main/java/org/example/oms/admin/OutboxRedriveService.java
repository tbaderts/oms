package org.example.oms.admin;

import org.example.common.model.cmd.OutboxRedriveResult;
import org.example.oms.admin.RedriveAudit.Kind;
import org.example.oms.admin.RedriveAudit.Outcome;
import org.example.oms.model.OutboxMessage;
import org.example.oms.repository.OutboxRepository;
import org.example.oms.service.OutboxNudge;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
    private final TransactionTemplate transaction;

    public OutboxRedriveService(
            OutboxRepository outboxRepository, OutboxNudge outboxNudge, RedriveAudit audit,
            PlatformTransactionManager transactionManager) {
        this.outboxRepository = outboxRepository;
        this.outboxNudge = outboxNudge;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * Un-parks message {@code id}. The call is audited once its transaction has ended, so the audit
     * never reports a redrive that did not happen, and its command-log row needs no second connection.
     *
     * @throws AdminNotFoundException no such message (it may have been published)
     * @throws OutboxNotParkedException the message exists but is not parked
     */
    public OutboxRedriveResult redrive(long id, String principal) {
        Attempt attempt = new Attempt();
        Outcome outcome = Outcome.ERROR;
        try {
            OutboxRedriveResult result = transaction.execute(status -> unpark(id, attempt));
            outcome = Outcome.REDRIVEN;
            return result;
        } catch (AdminNotFoundException e) {
            outcome = Outcome.NOT_FOUND;
            throw e;
        } catch (OutboxNotParkedException e) {
            outcome = Outcome.NOT_PARKED;
            throw e;
        } finally {
            String detail = attempt.unparked && outcome == Outcome.ERROR ? attempt.detail + " (not committed)" : attempt.detail;
            audit.record(Kind.OUTBOX, "outbox/" + id, outcome, principal, detail, attempt.orderId);
        }
    }

    /** What the transaction learned about the message, for the audit after it. */
    private static final class Attempt {
        private String detail = "";
        private String orderId;
        private boolean unparked;
    }

    private OutboxRedriveResult unpark(long id, Attempt attempt) {
        OutboxMessage before = outboxRepository.findById(id).orElseThrow(() -> notFound(id));
        attempt.orderId = before.getOrderId();
        attempt.detail = "orderId=" + before.getOrderId() + " topic=" + before.getTopic()
                + " deadLetterTopic=" + before.getDeadLetterTopic() + " parkedAt=" + before.getParkedAt();
        if (outboxRepository.unpark(id) == 0) {
            if (!outboxRepository.existsById(id)) {
                throw notFound(id);
            }
            throw new OutboxNotParkedException("Outbox message " + id + " is not parked (pending or held)");
        }
        attempt.unparked = true;
        long heldBehind = outboxRepository.countByTopicAndAggregateIdAndIdGreaterThanAndParkedAtIsNull(
                before.getTopic(), before.getAggregateId(), id);
        outboxNudge.afterCommit();
        return OutboxRedriveResult.builder()
                .outboxId(id)
                .topic(before.getTopic())
                .key(before.getAggregateId())
                .aggregateVersion(before.getAggregateVersion())
                .heldBehind((int) heldBehind)
                .build();
    }

    private static AdminNotFoundException notFound(long id) {
        return new AdminNotFoundException("No outbox message " + id + " (it may have been published)");
    }
}
