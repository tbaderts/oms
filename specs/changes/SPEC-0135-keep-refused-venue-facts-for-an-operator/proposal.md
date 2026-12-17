# Proposal — SPEC-0135: Keep refused venue facts for an operator

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

A venue reports facts: it filled, accepted, cancelled or rejected an order. They happened whether
or not the OMS can apply them. Today oms-core treats a refused fact like a refused request
(finding R-5 of the
[architecture review of 2026-12-16](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md)):

- `CommandListener` logs one WARN line, counts `oms.commands.consumed{outcome="refused"}` and
  acknowledges the record. `CommandDispatcher` writes a `REFUSED` command-log row, which has the
  reason but not the payload.
- So a fill that arrives after the OMS expired or closed the order (`OrderExpiryService`,
  `EndOfDayService`), or a fill that would overfill, is gone from Kafka. Its quantity and price
  survive only in a log line. No alert watches the refused counter.
- The same holds for an accept, cancel or reject the state machine refuses. After a dead-lettered
  accept, every fill of that order is refused (`Order must be in LIVE state`) and forgotten, so
  redriving the accept later does not bring the fills back.

Operations is affected: the OMS and the venue disagree about a position, and nothing tells anyone.
The local stack shows no refused venue command in the last seven days (186 fills and 174 accepts
applied), so the case is rare, which is why it has to raise an alert when it does happen.

## What Changes

- Every command type states whether its refusal is **final** or **kept**:

  | Command types | Sent by | A refusal is |
  |---|---|---|
  | `ExecutionCreateCmd`, `OrderAcceptCmd`, `OrderRejectCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd`, `OrderReplaceCmd` | the venue | **kept** |
  | `OrderCreateCmd`, `OrderCancelRequestCmd`, `OrderReplaceRequestCmd` | a client | final |
  | `OrderPlaceCmd` | a trader | final |
  | `OrderExpireCmd`, `OrderCloseCmd`, `ExecutionBustCmd`, `ExecutionWhackCmd`, `ExecutionCorrectCmd` | operations and the schedulers | final |

- A kept refusal that arrived over Kafka is written to the command dead-letter topic
  (`<command topic>.oms-core.DLT`) at once, without retries: the record's original key and value,
  and the refusal reason as the exception message. The partition moves on.
- A **repeat** of a fact that was already applied stays final, as today: a `commandId` the order
  already applied, and a fill whose `(orderId, execId)` is already stored. It is acknowledged and
  not dead-lettered; this is what keeps redelivery idempotent.
- A repeated fill is recognised before the fill is validated, so it is always refused with
  `Execution already applied`. Today it gets that reason only while the order is still LIVE and
  the quantity still fits; otherwise the reason is the order's state or the overfill. The reason
  changes on REST too; the status (400) does not.
- The operator works with what exists: the oms-ui **Dead letters** view shows the fact and the
  reason, and **Redrive** (SPEC-0099) sends it through oms-core again once the cause is gone.
  A redriven fact that is refused again is dead-lettered again.
- The existing alert `oms-dead-letters` fires on it, and the dead-letter counter says by its
  `exception` tag that it was a refused venue fact and not a fault.
- The command log still gets its `REFUSED` row, and `oms.commands.consumed` still counts `refused`.

No **BREAKING** change: no contract, topic or table changes. What changes for a consumer of the
dead-letter topic is that it now also holds refused venue facts.

## Scope

### In scope

- The final-or-kept decision per command type, declared once with the type's other attributes.
- Dead-lettering a kept, non-repeat refusal on the Kafka path, with reason, metric and log line.
- Telling a repeated fill (`execId` already stored) from other refusals on the Kafka path.
- The runbook of `oms-dead-letters`, the Kafka pattern and the exception-handling page.

### Out of scope

- **REST.** A venue fact sent over the command API is answered with its refusal as today; the
  caller has the answer and keeps the fact. Nothing is dead-lettered for it.
- **A suspense table**, and any new API or screen. The dead-letter topic already has the payload,
  the reason, a screen, a redrive and an alert.
- **Applying a fact the state machine refuses**, for example booking a late fill on an expired
  order. The operator books such a fact outside the OMS; a command for it would be a change to the
  order lifecycle and is a ticket of its own.
- **How long a dead letter is kept.** The dead-letter topic keeps the broker's default retention
  (seven days). The payload in the command log (SPEC-0146) is what will keep it longer.
- **The REST answer for a repeated `execId`** (409 instead of 400): SPEC-0145.
- **Telling the sender** of a final refusal that arrived over Kafka: there is no reject message to
  a client today, and this ticket adds none.
- **Holding the later commands of the same order** behind a dead letter: SPEC-0149.
- **More alert rules** on refused or failed commands: SPEC-0140.

## Acceptance Criteria

- **AC-1** — Given a market order that the OMS has expired, when an `ExecutionCreateCmd` for it
  arrives on the command topic, then exactly one record is written to the command dead-letter
  topic with the original key and value bytes and an exception message that contains
  `Order must be in LIVE state`; the order has no new execution and no new event; the command log
  has one `REFUSED` row for the fill; and a later command on the same partition is applied sooner
  than the retry window (`kafka.error-policy.retry-for`) lasts.
- **AC-2** — Given a LIVE market order, when an `ExecutionCreateCmd` arrives whose `lastQty` would
  take `cumQty` above `orderQty`, then exactly one record is written to the command dead-letter
  topic with an exception message that contains `exceed orderQty`, and the order's `cumQty` is
  unchanged.
- **AC-3** — Given each of the fifteen command types, when a command of that type is refused over
  Kafka for a reason that is not a repeat, then it is dead-lettered exactly when its type is one of
  the six kept types of the table above, and is acknowledged without a dead letter otherwise.
- **AC-4** — Given a fill that was applied and filled its order, when the same
  `ExecutionCreateCmd` is delivered again (same `commandId`), and when a fill with the same
  `(orderId, execId)` arrives under another `commandId`, then each is refused and acknowledged,
  the second with a reason that contains `Execution already applied`, no record is written to the
  dead-letter topic, and the order still has one execution with that `execId`.
- **AC-5** — Given a venue fact sent over the command API (REST) that is refused, when the answer
  is returned, then its status and body are what they are today, and no record is written to the
  dead-letter topic. The one difference is the message of a fill whose `execId` is already stored:
  it is 400 as today, and its message always contains `Execution already applied`.
- **AC-6** — Given a fill that was dead-lettered because its order was still UNACK, when the order
  is then accepted and the dead letter is redriven with
  `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive`, then the fill
  is applied once: one execution, the order's `cumQty` raised by `lastQty`, and an `APPLIED`
  command-log row. Given the redrive happens while the order is still UNACK, then the fill is
  refused again and a second dead letter is written.
- **AC-7** — Given the counters of oms-core, when a kept refusal is dead-lettered, then
  `kafka.dead.letters{service="oms-core", topic=<command topic>, side="consumer", exception="VenueFactRefusedException"}`
  and `oms.commands.consumed{type=<type>, outcome="refused"}` each grow by one, and
  `oms.commands.consumed{outcome="failed"}` does not grow.
- **AC-8** — Given the provisioned alert rules, when `kafka_dead_letters` of oms-core grows by a
  refused venue fact, then the rule `oms-dead-letters` fires for `service_name="oms-core"` and the
  command topic.
- **AC-9** — Given a venue fact that oms-core refuses, when it is dead-lettered, then oms-core
  writes one WARN line that names the command type, the order id, the reason and the dead-letter
  topic, and no ERROR line.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base |
| Contracts (OpenAPI / Avro) | none |
| Data (tables, migrations) | none |
| Events / Kafka topics | No new topic. `<command topic>.oms-core.DLT` also receives refused venue facts, with the usual `kafka_dlt-*` headers |
| Consumers (oms-ui, downstream) | oms-ui: no change; the Dead letters view shows the new records with their reason. oms-exchange-simulator: no change |
| Knowledge base | `architecture/patterns/kafka-messaging.md` (rule 4), `framework/exception-handling.md` (Kafka outcome table), `infrastructure/observability.md` (runbook `oms-dead-letters`), `domain/concepts/execution-reporting.md` if it describes refused fills, `log.md` (R-5 closed) |

## Open Questions

- [resolved] Dead-letter topic or suspense table? → assumption: the dead-letter topic. It keeps
  the payload and the reason, and the screen, the redrive and the alert exist. A suspense table
  would add a table, an API and a screen for the same result, and overlaps with the payload column
  of SPEC-0146. The cost of this choice is the seven-day retention named under Out of scope.
- [resolved] Which types are the venue's facts? → assumption: the six types the venue role may
  send, which are also the six oms-exchange-simulator sends. The goal names four; the other two are
  `OrderCancelRejectCmd` and `OrderReplaceCmd`. A refused replace means the venue works another
  quantity or price than the OMS shows, so it is kept too. It is one flag per type.
- [resolved] Is `OrderExpireCmd` a venue fact? → assumption: not now. Only the OMS's own expiry
  step and operations send it; that step dispatches in process, not over Kafka. When a venue adapter
  reports expiries, busts or corrections, that type's flag changes.
- [resolved] Is a kept refusal over REST dead-lettered too? → assumption: no, see Out of scope.
- [resolved] A new alert rule, or the existing one? → assumption: the existing `oms-dead-letters`.
  It already fires on every growth of the counter, and its runbook gains the refused-fact case.
  Its known blind spot stays: a dead letter within five minutes after a restart of oms-core.
- [resolved] Why does a REST message change in a ticket about Kafka? → A repeated fill on an order
  that is FILLED by now is refused today with `Order must be in LIVE state`. Acknowledged over
  Kafka with that reason, it would look like a refused fact that was not kept. Refusing it first,
  with its true reason, is one check moved in the pipeline both paths share (design D3). The 409
  for it stays with SPEC-0145.
- [resolved] Can a fact be dead-lettered twice? → yes: when oms-core stops between writing the
  dead letter and committing the offset, the record is delivered and dead-lettered again. Delivery
  is at-least-once; the operator sees two records with the same original offset.
