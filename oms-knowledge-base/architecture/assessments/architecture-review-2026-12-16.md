---
type: Assessment
title: "OMS Core Architecture Review (2026-12-16)"
description: "Review of the oms-core code as on main at 02bcdc8 against ten architecture priorities (transactional safety, idempotence, ordering by key, audit trail, tracing, KPIs, exception handling, concurrency, throughput, business logging), with findings R-1 to R-23 and a suggested order of work."
tags: [architecture, review, transactions, idempotence, ordering, audit, tracing, metrics, exception-handling, concurrency, throughput, logging]
status: draft
updated: "2026-12-16T18:00:00Z"
point_in_time: true
generated: { by: claude-code/claude-fable-5-2, at: "2026-12-16T18:00:00Z" }
---
# OMS Core Architecture Review — 2026-12-16

**Scope:** the oms-core command path, event log, outbox relay, scheduled jobs, metrics, tracing and
logging, as on `main` at commit `02bcdc8`.
**Method:** the code, configuration and Liquibase changelogs were read; no test or load run was
made for this review. Each finding names the classes it rests on. Where a consequence is reasoned
from the code and not reproduced, the finding says so.
**Not covered:** security (see TD-15 in the
[Technical Debt Register](../technical-debt/technical-debt-register.md)), the query path, the
archive and retention jobs, the other services and the UI.

Earlier reviews: [October 2026](architecture-review-2026-10-30.md) and
[November 2026](event-sourcing-cqrs-review-2026-11-07.md). Most of their findings are closed; this
review does not repeat them.

## 1. Verdict

The core design is sound for the ten priorities. A command runs in one PostgreSQL transaction that
writes the order, its event and its outbox rows together. Commands on one order tree run one after
the other under a row lock. Three natural keys and two unique constraints make redelivery harmless.
One relay publishes each key's messages in commit order.

The weaknesses are at the edges of that design, not in it. Four matter most:

1. **A fault inside a pipeline task is treated as a business refusal** (R-1). A Kafka command that
   hits one is acknowledged and not retried, so a fill can be lost. This is the one finding that
   can lose data.
2. **Nothing bounds a wait** (R-3, R-4). There is no lock, statement or transaction timeout, and
   the price service is called with a database connection held.
3. **The latency KPIs stop before commit** (R-14). They cannot show the outbox relay falling
   behind, which is the first throughput ceiling expected at the target load.
4. **Two per-fill costs grow with the size of an order** (R-19, R-20): the relay's snapshot lookup
   and the average-price sum.

| Priority | Assessment | Findings |
|---|---|---|
| Transactional safety and consistency | Strong design, one serious gap | R-1, R-2, R-3, R-4, R-5 |
| Idempotence | Strong on Kafka, optional on REST | R-6 |
| Strict ordering by key | Strong outbound, a gap inbound | R-7, R-8 |
| Full audit trail | Complete for applied commands, thin for refused ones | R-9, R-10, R-11 |
| Traceability and trace propagation | Adequate; the outbox splits every trace | R-12, R-13 |
| KPI transparency | Many metrics; the headline timers measure the wrong interval | R-14, R-15, R-16, R-17 |
| Exception handling | The weakest area | R-1, R-18 |
| Concurrency | Strong; waits are unbounded | R-2, R-4 |
| Throughput at low latency | Not at the target yet; ceilings are known | R-19, R-20, R-21, R-22 |
| Logging of business facts | The facts are logged, under too much noise | R-23 |

Severity is as in the register: **H** risks wrong behaviour or data, **M** costs effort,
performance or operability, **L** is untidy.

## 2. Transactional safety and consistency

**What holds.**
- `CommandDispatcher.dispatch` opens the transaction that every processor joins. The order row, the
  `order_events` row, the outbox rows, the projection row and the APPLIED command-log row commit or
  roll back together.
- A refused command sets rollback-only in its processor, so a pipeline that stopped halfway leaves
  nothing behind.
- `OrderEventAppender` is the only writer of the event log and the outbox.
  `KafkaOutboxArchitectureTest` keeps `KafkaTemplate` out of the command path.
- `order_events` is partitioned by month, where PostgreSQL cannot enforce `(order_id, version)`
  across partitions. Changelog 017 keeps the keys in `order_event_keys`, written by a trigger in
  the same statement, under the constraint names the appender maps. This was done carefully.

### R-1 (H) A fault inside a pipeline task becomes a business refusal

- **What happens.** `TaskOrchestrator.executeTask` catches every exception a task throws and
  returns `TaskResult.failed`. The processors then return an unsuccessful `ProcessorResult`, which
  the dispatcher logs as REFUSED. Only a `ConcurrencyFailureException` is rethrown
  (`PipelineResults.rethrowConcurrencyFailure`), and `OrderCreateCommandProcessor` does not rethrow
  even that.
- **Consequence on Kafka.** `CommandListener.handle` acknowledges every refusal. A fill whose
  `PersistExecutionTask` or `PublishExecutionEventTask` fails on a cancelled statement, a full
  disk, a mapping bug or a `NullPointerException` is recorded as REFUSED and its offset is
  committed. It is not retried and not dead-lettered.
- **Consequence on REST.** The caller gets `400` for a server fault and has no reason to retry.
- **The error policy is bypassed.** `ErrorClassifier` (oms-kafka-errors) says an unavailable
  database is retried and a programming error is dead-lettered at once. That table only sees
  exceptions thrown outside a task: decoding, the tree lock, the dispatcher's flush.
- **Evidence.** `PipelineResultsTest.otherFailuresAreLeftToTheCaller` pins that other failures are
  not rethrown, and no caller acts on them. Not reproduced end to end. A connection that is lost
  outright probably fails the rollback as well, which does throw; that path was not tested.
- **Suggested fix.** Separate the two meanings of a failed task. A refusal is a result with a
  message and no exception (`TaskResult.failed(name, message)`), or a `DuplicateCommandException`.
  Any other failed result that carries an exception is a fault: rethrow it from every processor,
  through one helper next to `rethrowConcurrencyFailure`. Then the error policy and the `500`
  answer apply. Add a listener test in which a task throws `QueryTimeoutException` and the record
  is not acknowledged.

### R-2 (M) A refused command needs two database connections at once

- **What happens.** `CommandDispatcher.dispatchBound` writes the REFUSED or FAILED row through
  `CommandLogWriter.writeOnItsOwn` (`PROPAGATION_REQUIRES_NEW`) while the command's own transaction
  is still open and still holds its connection and its order lock.
- **Consequence.** When the pool (32) is nearly used up, every thread that refuses a command holds
  one connection and waits for a second. They wait on each other until Hikari's 30 s connection
  timeout. The write then fails, which `CommandLogWriter` counts and swallows. Fills on the same
  pool stall meanwhile. Reasoned from the code, not reproduced.
- **Suggested fix.** Let the dispatcher run the command in a `TransactionTemplate` and write the
  REFUSED or FAILED row after that transaction has ended. One connection per command, and the
  order lock is released sooner.

### R-3 (M) The price service is called inside the database transaction

- **What happens.** The rule `reference-price-available` in `OrderRules` calls
  `PriceServiceReferencePriceSource.lastPrice` for MARKET orders. It runs inside the create
  transaction, after the rules before it have already used the connection. The call can take about
  4 s (connect 1 s, read 3 s). There is no cache and no circuit breaker.
- **Consequence.** A slow price service holds one connection per MARKET create for seconds. Creates
  and Kafka commands share one pool, so fills wait behind them.
- **What is right.** The call comes before the account limit lock, so it is not made under that
  lock.
- **Suggested fix.** Fetch the reference price before the transaction starts, or serve it from a
  cache with a short lifetime and open a circuit after repeated failures. Consider a separate
  connection budget for REST creates and for Kafka commands.

### R-4 (M) No lock, statement or transaction timeout

- **What happens.** `TreeLock` and `AccountLimitRepository.findLockedByAccount` use
  `SELECT … FOR UPDATE` with no timeout. `application.yml` sets no `lock_timeout`, no
  `statement_timeout` and no transaction timeout. Only `PartitionMaintenance` sets a lock timeout,
  for its own statement.
- **Consequence.** A command waits for a lock for as long as its holder lives. A consumer thread
  that waits past `max.poll.interval.ms` (5 minutes by default) is removed from the group, and its
  partition is redelivered.
- **The code is already prepared.** `CommandBackOffs` treats a lock timeout as a concurrency
  failure and retries it. No timeout is configured, so that path never runs.
- **Suggested fix.** Set `lock_timeout` (a few seconds), `statement_timeout` and
  `idle_in_transaction_session_timeout` on the pool's connections, and a Hikari
  `connection-timeout` well under 30 s.

### R-5 (M) A refused venue fact is acknowledged and kept nowhere

- **What happens.** `ValidateExecutionTask` refuses a fill whose order is not LIVE, and
  `CalculateOrderQuantitiesTask` refuses one that would overfill. Both are acknowledged on Kafka.
- **Why it matters.** A fill is a fact the venue reports, not a request. An expiry or a close is
  decided inside the OMS (`OrderExpiryService`, `EndOfDayService`), so a fill can arrive after it.
  The trade happened either way.
- **What is left of it.** A WARN line, a REFUSED command-log row without the payload (R-9) and the
  counter `oms.commands.consumed{outcome="refused"}`. No alert watches that counter (R-15).
- **Suggested fix.** Decide per command type whether a refusal is final. For the venue's facts
  (`ExecutionCreateCmd`, `OrderAcceptCmd`, `OrderCancelCmd`, `OrderRejectCmd`) route a refusal to
  the dead-letter topic, or to a suspense table, so that an operator can apply or book it. Alert on
  every one.

## 3. Idempotence

**What holds.**
- Creates are unique on `(session_id, cl_ord_id)`, fills on `(order_id, execid)`, and every command
  with a commandId on `(order_id, command_id)`.
- Each has a lookup as the fast path and a unique constraint as the safety net, and the lookup runs
  under the order's row lock. `PersistOrderTask` says so in its own comment.
- Scheduler commands carry derived ids (`EXP-<order>-<day>`, `EOD-<order>-<day>`), so a repeated
  run is refused as a duplicate.
- The relay publishes at least once. Messages carry the event version, so a consumer can drop a
  repeat.

### R-6 (M) `commandId` and `correlationId` are optional on REST

- **What happens.** The command API requires only `type` (`oms-cmd-api.yml`, schema `Command`).
  `DeduplicateCommandTask` skips a command without a commandId and relies on the state
  precondition.
- **Consequence.** The task's own comment gives the case the precondition misses: after a cancel
  request and a cancel reject, a resent cancel request is accepted again. A REST client that
  retries after a timeout is in that case.
- **Also.** A fill resent with the same `execId` is refused as a plain validation failure (`400`),
  while a resent commandId answers `409 duplicate-command`. One meaning, two answers.
- **Suggested fix.** Require `commandId` on REST for every command except the create (or accept an
  `Idempotency-Key` header and copy it in). Generate a `correlationId` at the boundary when the
  caller sends none (R-12 depends on it). Mark a repeated `execId` as a duplicate.

## 4. Strict ordering by key

**What holds.**
- Every record of an order tree has the root order id as its Kafka key
  (`OrderEventAppender.partitionKey`), on all four topics.
- `TreeLock` locks the root before the member, so a tree's commands run one after the other and
  cannot deadlock on each other.
- `outbox_seq` hands out single ids, taken under that lock, so id order is commit order within a
  key. `OutboxRepository.claimPending` also refuses to publish a higher version of an order ahead
  of a lower one.
- The relay sends a key's next row only after the previous one is acknowledged, holds a key behind
  a parked or backing-off row, and keeps a key out of a new drain while one of its sends is
  unsettled.
- The producer is idempotent with at most five requests in flight.

### R-7 (M) A dead-lettered command does not hold the commands behind it

- **What happens.** The outbox holds a key behind a parked row. The command consumer does not:
  when `commandErrorHandler` dead-letters a record, the partition moves on.
- **Consequence.** The next commands of the same order are applied without it. A dead-lettered
  accept is followed by fills that are refused because the order is not LIVE, and those refusals
  are final (R-5). Redriving the accept later does not bring the fills back.
- **Suggested fix.** Smallest step: the dead-letter alert's runbook says to check the same key's
  later commands in the command log. Stronger: keep a small table of held root order ids, written
  when a command is dead-lettered and cleared by its redrive; the listener sends a command for a
  held key to the dead-letter topic too, so a redrive in offset order restores the sequence.

### R-8 (L) A send still in flight when relay leadership moves can arrive late

- **What happens.** A drain that times out leaves its unacknowledged sends with the producer, which
  keeps retrying them for the error policy's window. If the instance loses relay leadership in that
  time, the new leader publishes the same rows and later ones, and the old send can land after
  them. The in-flight guard in `OutboxRelay` is per instance.
- **Consequence.** A consumer can see version 4, then 5, then 4 again. It needs both a slow broker
  and a leadership change at once. Reasoned from the code, not reproduced.
- **Suggested fix.** State in the Kafka contract that consumers ignore a version at or below the
  last one they applied for an order, and test that in the streaming service.

## 5. Full audit trail

**What holds.**
- Every applied command leaves an event with the command itself, its ids, the principal, the
  source, a diff of what changed and a snapshot, plus an APPLIED command-log row in the same
  transaction.
- Refused and failed commands leave a command-log row with the reason.
- A change one order causes on another names its cause (`caused_by_order_id`,
  `caused_by_version`).
- Snapshots are versioned and upcast on read.

### R-9 (M) The command log does not keep what a refused command asked for

- **What happens.** `CommandLogEntry` has no payload column. An applied command's payload is in
  `order_events.transaction`. A refused or failed command's payload exists only in the INFO line
  that logs it on arrival and, for Kafka, in the topic until retention removes it.
- **Not logged at all.** A command refused for a missing role (`CommandAuthorizer`) and a body
  that fails validation never reach the dispatcher. The first leaves a WARN line.
- **Suggested fix.** Add a `payload` column (jsonb) to `command_log`, filled for REFUSED and FAILED
  rows. Write a FORBIDDEN row for a command refused on its role.

### R-10 (M) The completeness check samples 60 orders every five minutes

- **What happens.** `EventLogReconciler` compares 50 recent and 10 random orders with their latest
  event and reports through the gauges `oms.event_log.inconsistent` and `oms.event_log.gaps`.
- **Consequence.** At 200 orders per second that is about one order in a thousand. No alert rule
  reads the two gauges.
- **Why it matters.** The log is complete by discipline, not by construction
  ([ADR-008](../decisions/ADR-008-no-event-sourcing-framework.md)). This check is what stands
  behind the discipline.
- **Suggested fix.** Add a set-based check over `order_event_keys`: for every order changed since
  the last run, `orders.tx_nr` equals the highest version and the number of keys. It is one query
  and reads no snapshot. Keep the sampled snapshot comparison. Alert when either gauge is above 0.

### R-11 (L) Redrives are audited by a log line only

`RedriveAudit` writes one log line and a counter; its comment says the line is the history. An
operator replaying a command into the command topic is an audit fact that should outlive log
retention. Write it to `command_log` with a source of its own.

## 6. Traceability and trace propagation

**What holds.**
- A REST command and a Kafka command each run in one trace: the entry span, the processor, the
  pipeline and one span per task, with the order id and correlation id as span attributes.
- Kafka templates and listener containers propagate the W3C trace context.
- Every event stores `commandId`, `correlationId` and `causationId`.

### R-12 (M) The outbox splits every flow into two traces that are sampled separately

- **What happens.** The command's trace ends at commit. The relay publishes in a new trace
  (`MessagePublisher.publishAsync`). This is a recorded choice
  ([Logging and Tracing](../patterns/logging-and-tracing.md)); the two halves are joined by
  searching for `oms.correlation_id`.
- **Two limits of that join.** A REST command need not carry a correlation id (R-6), and then
  nothing joins the halves. Each half takes its own sampling decision: at the default probability
  of 0.1, one flow in a hundred has both.
- **Consequence downstream.** The streaming service and the simulator continue the relay's trace,
  so a consumer's trace never leads back to the command that caused the message.
- **Suggested fix.** Store the command's `traceparent` on the outbox row, next to
  `correlation_id`. The publish span then either continues that trace or carries a span link to
  it, and takes its sampling decision. One nullable column and a few lines in the appender and the
  publisher.

### R-13 (L) Business ids are in the MDC only on the Kafka path

`CommandListener` puts `commandId` and `correlationId` in the MDC. A REST command and a scheduler
command have neither, and `orderId` is never in the MDC, only in message text. Set all three, with
the command type, in `CommandDispatcher`, the one place every entry point passes through.

## 7. KPI transparency

**What holds.**
- Order flow: events by type, orders by state, fill count and quantity, all counted after commit.
- Processing: a timer with histogram per processor, pipeline and task, tagged with outcome and
  error class.
- Outbox: pending, stuck, oldest age, publish time per topic.
- Operations: leadership, replication lag, dead letters, pre-trade refusals by limit, end-of-day
  results, redrives.
- Eleven alert rules and the dashboards are provisioned from the repository.

### R-14 (M) The SLA timers stop before the order is persisted

- **What happens.** `SetOrderStateTask` stamps `ackTime` and `marketSendTime` one after the other,
  before `PersistOrderTask` runs. `OrderSlaRecorder` records `oms.order.time_to_ack` and
  `oms.order.oms_processing_time` at that moment.
- **Three consequences.**
  - Neither includes the insert, the event append, the commit or the response.
  - For a market order the two timers measure the same interval, a few microseconds apart.
  - A create that then fails, a duplicate for instance, is still recorded.
- **What is missing.** `oms_processing_time` is documented as "ingress until we released the order
  downstream". The order is released when the relay's send is acknowledged, and no timer covers the
  time a row waits in the outbox. `oms.outbox.oldest.age` is a gauge of the worst row only.
- **Why it matters now.** The relay is the first ceiling expected at the target load. When it
  falls behind, both SLA timers and the SLA alert stay flat.
- **Suggested fix.** Record the two timers after commit. Add `oms.outbox.dwell`, a histogram from
  the row's `created_at` to its acknowledgement, per topic. Define `oms_processing_time` as received
  to published, or rename it to what it measures.

### R-15 (M) Conditions that are measured but raise no alert

No rule reads these, although each is measured:

| Condition | Meter |
|---|---|
| Commands refused or failed, by type | `oms.commands.consumed{type,outcome}` |
| A command-log row that could not be written | `oms.command_log.write_failures` |
| Event log inconsistent or with gaps | `oms.event_log.inconsistent`, `oms.event_log.gaps` |
| Command consumer falling behind | consumer group lag; SPEC-0133, in progress, puts it on a dashboard |
| Outbox backlog growing | `oms.outbox.pending` (only the oldest age alerts) |
| End-of-day failures | `oms.end-of-day.failures{step,venue}` |

### R-16 (L) `exDestination` is a metric tag with no bound

`OrderSlaRecorder` tags the four SLA histograms with the order's `exDestination`, a free string in
the contract. `VenueResolver` already guards its own counter against this ("client input must not
grow the series"). Tag with the resolved venue, or `OTHER`.

### R-17 (L) Orders-by-state runs eight counts per export on every instance

`OrderFlowMetrics` registers one gauge per state that runs `countByState` on each export, every
15 s, on each instance. With 30 days of closed orders kept, the CLOSED count scans a large index.
Read all states in one grouped query, cache it for the export interval, and run it on one
instance or on the replica.

## 8. Exception handling

**What holds.**
- One error policy for every Kafka consumer and producer, in a shared library, with a pinned
  classification table.
- The command listener does not catch; a failure reaches the container's error handler. A record
  that cannot be decoded reaches the dead-letter topic with its original bytes.
- A concurrency failure is retried without spending the retry budget.
- REST errors are problem details with stable type URIs.
- The relay tells an unreachable broker from a bad message, and parks what it cannot publish
  where an alert sees it.

R-1 is the main finding of this section: the policy above does not apply inside a pipeline.

### R-18 (L) One failure is logged three times

A task catches `Exception`, logs it at ERROR and wraps it. `TaskOrchestrator.executeTask` logs it
again at ERROR with the stack trace. The processor logs it a third time (`Task failed: …`). Keep
the stack trace in one place, the orchestrator, and drop the catch-and-wrap blocks in the tasks.

## 9. Concurrency

**What holds.**
- Lock first, then read, then change: a command sees the order as the previous command left it.
- The version check stays as a safety net under the lock: two writers of one version collide on
  `uq_order_events_order_id_version`.
- Instance-wide roles (relay, scheduler) are session-level advisory locks on a connection outside
  the pool, checked before every batch, with TCP keepalive and a socket timeout.
- The relay drains one batch at a time per instance and claims rows with `FOR UPDATE`, waiting for
  another relay's rows instead of skipping them.

The findings are R-2 (two connections per refused command) and R-4 (unbounded waits).

**Known and measured, not yet in the register.** Creates of one account run one after the other
under the account's limit-row lock, and `OrderRepository.sumOpenExposure` sums every open order of
the account under that lock. The [Create Path Profile](create-path-profile-2026-12-09.md) measured
this as 78% of a create at concurrency 8 and proposes a running exposure updated conditionally.

## 10. Throughput at low latency

The [Load Baseline (2026-12-08)](load-baseline-2026-12-08.md) measured 187 commands per second on
one instance. Nothing above that has been measured. The findings below are costs that grow with
load or with the size of an order.

### R-19 (M) The relay reads and deletes one row at a time, and its snapshot lookup has no index

- **Per row.** `OutboxPayloads.resolve` runs `findByOrderIdAndVersion` for each pointer row and
  `findByOrderIdAndExecId` for each execution row. `OutboxRelay.apply` deletes each acknowledged
  row on its own.
- **The lookup.** Since changelog 017 moved the unique keys to `order_event_keys`, `order_events`
  has no index on `(order_id, version)`. The lookup uses `idx_order_events_order_id` in every
  monthly partition and filters on the version, so it reads every event of the order. For an order
  with hundreds of fills each published message costs hundreds of row reads. `OrderReplayService`
  uses the same access path.
- **Suggested fix.**
  - Replace `idx_order_events_order_id` with an index on `(order_id, version)`; it serves the
    queries by `order_id` alone as well.
  - Read a batch's snapshots and executions in one query each, and delete the acknowledged rows in
    one statement.
  - Then raise `OUTBOX_BATCH_SIZE` and measure.

### R-20 (M) Each fill sums all earlier fills of the order and of its tree

- **What happens.** `CalculateOrderQuantitiesTask` calls `sumNotionalByOrderId`, and
  `RippleToParentTask` calls `sumNotionalByRootOrderId`, on every fill.
- **Consequence.** The cost of a fill grows with the number of fills before it. A client order
  worked in a thousand slices reads a thousand executions twice for its last fill.
- **Suggested fix.** Keep a running notional on the order (the sum of `lastQty × lastPx`, which is
  exact in `BigDecimal`) and derive `avgPx` from it. A bust or a correction subtracts and adds.
  The reconciler can compare the running value with the sum.

### R-21 (L) Write amplification per event

- The order is serialized three times per event: when loaded (`LoadedOrders.remember`), for the
  diff (`LoadedOrders.toJson`) and for the snapshot (`OrderSnapshotCodec.encode`).
- `Order` has no dynamic update, so every change writes every column.
- `order_events` carries seven indexes, and each insert also writes `order_event_keys` with two
  more.
- `saveAndFlush` in the appender and in several tasks sends each statement on its own, so the
  configured JDBC batch size of 50 has little to batch.

None of these is wrong. Measure them in the next profile before changing any.

### R-22 (M) No load run has the shape of the target

The baseline used one account, one fill per order, eight creates in flight and one instance. The
ceilings that matter at the target (the relay, the commit rate, the account lock spread over many
accounts) are reasoned, not measured. Run the suite with many accounts, several fills per order
and two or more instances before sizing a deployment. Fix R-14 first, or the run cannot show
outbox delay.

## 11. Logging of the important business facts

**What holds.**
- Each applied change has one line that states the fact. For a fill:
  `Recorded FILL v7 - orderId=…, execId=…, lastQty=…, lastPx=…, cumQty=…, leavesQty=…, state=…`.
- Refusals are logged at WARN with the reason. Pre-trade refusals name the rule, the limit and the
  attempted value.
- Logs are exported over OTLP with trace ids and the MDC as attributes.

### R-23 (M) The fact line is one of about twelve INFO lines per command

- **Count.** A fill writes about twelve INFO lines on the command path: the full command on
  arrival, the processor's start, the pipeline's start, one line from each of five tasks, a line
  for each skipped task, two summaries of the pipeline and the listener's result. The relay adds
  one per published message, three per fill.
- **At the target.** 1,000 fills per second is about 15,000 lines per second, each exported to
  Loki.
- **Payloads at INFO.** `CommandController` and `CommandListener` log the whole command, account
  and quantities included, on every arrival.
- **The create's fact is spread out.** `Recorded NEW_ORDER v1 for order …` has no account, symbol,
  side, quantity or price; those are in other lines.
- **Suggested fix.** One INFO line per applied command with the business fields, one WARN line per
  refusal, one ERROR line per fault. Move the step lines, the pipeline summaries, the relay's
  `Published …` line and the payloads to DEBUG. With R-13 every line also carries the order id.

## 12. Suggested order of work

Each step is a spec ticket; none was started.

1. **R-1**, with the decision R-5 asks for. It is the only finding that can lose a command.
2. **R-4, R-2, R-3**: bound every wait, then remove the two places a connection is held longer
   than the work needs.
3. **R-14, R-15, R-23**: make the timers and alerts say what happens, and cut the log volume,
   before the next load run.
4. **R-19, R-20**, then the load run of **R-22**.
5. **R-6, R-9, R-10, R-12**: required command ids, payloads of refused commands, the set-based
   completeness check, trace context on the outbox row.
6. **R-7** when the first dead-lettered accept or fill shows what the runbook needs.

The remaining findings (R-8, R-11, R-13, R-16, R-17, R-18, R-21) are small and can ride along with
a ticket that touches the same class.

## Appendix: source references

All under `oms-core/src/main/java/org/example/`:

| Area | Classes |
|---|---|
| Dispatch and command log | `oms/service/command/CommandDispatcher.java`, `oms/service/commandlog/CommandLogWriter.java`, `oms/model/CommandLogEntry.java` |
| Entry points | `oms/api/CommandController.java`, `oms/config/CommandListener.java`, `oms/config/KafkaConsumerConfig.java`, `oms/config/CommandBackOffs.java` |
| Pipelines | `common/orchestration/TaskOrchestrator.java`, `oms/service/PipelineResults.java`, `oms/service/command/OrderCreateCommandProcessor.java`, `oms/service/execution/ExecutionCommandProcessor.java`, `oms/service/lifecycle/OrderLifecycleCommandProcessor.java` |
| Fill tasks | `oms/service/execution/tasks/ValidateExecutionTask.java`, `oms/service/execution/tasks/CalculateOrderQuantitiesTask.java`, `oms/service/execution/tasks/PersistExecutionTask.java`, `oms/service/tree/RippleToParentTask.java` |
| Create tasks and limits | `oms/service/command/validation/OrderRules.java`, `oms/service/command/tasks/SetOrderStateTask.java`, `oms/service/command/tasks/PersistOrderTask.java`, `oms/service/limits/PreTradeLimitService.java`, `oms/service/limits/PriceServiceReferencePriceSource.java` |
| Event log and locks | `oms/service/OrderEventAppender.java`, `oms/service/command/LoadedOrders.java`, `oms/service/tree/TreeLock.java`, `oms/service/lifecycle/tasks/DeduplicateCommandTask.java`, `oms/service/reconciliation/EventLogReconciler.java` |
| Outbox | `oms/service/OutboxRelay.java`, `oms/service/OutboxPayloads.java`, `oms/service/MessagePublisher.java`, `oms/repository/OutboxRepository.java`, `oms/service/leadership/Leadership.java` |
| Metrics | `oms/service/sla/OrderSlaRecorder.java`, `oms/service/metrics/OrderFlowMetrics.java`, `oms/config/OmsConfig.java`, `oms/service/calendar/VenueResolver.java` |
| Admin | `oms/admin/RedriveAudit.java`, `oms/security/CommandAuthorizer.java` |

Also read: `oms-core/src/main/resources/application.yml`,
`oms-core/src/main/resources/logback-spring.xml`,
`oms-core/src/main/resources/db/changelog/015-pointer-outbox-and-pooled-sequences.yaml`,
`oms-core/src/main/resources/db/changelog/017-partition-order-events.yaml`,
`oms-core/grafana/provisioning/alerting/oms-rules.yml`,
`oms-kafka-errors/src/main/java/org/example/kafka/errors/ErrorClassifier.java`,
`oms-contracts/src/main/openapi/oms-cmd-api.yml` and
`oms-core/src/test/java/org/example/oms/service/PipelineResultsTest.java`.
