# Proposal — SPEC-0134: Rethrow pipeline task faults instead of refusing commands

> **Stage 1 of 3 — why and what, not how.** The acceptance criteria below are the contract that
> the verify stage checks. If they are vague, the goal cannot be proven met.

## Why

Ticket goal: a fault inside a pipeline task is no longer treated as a business refusal. This closes
findings R-1 and R-18 of the
[2026-12-16 review](../../../oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md).
R-1 is the one finding of that review that can lose a command.

How oms-core behaves today:

- `TaskOrchestrator.executeTask` catches every exception a task throws and returns
  `TaskResult.failed(taskName, exception)`. The pipeline result is then unsuccessful, exactly as it
  is when a task refuses a command with a message.
- The five command processors (`OrderCreateCommandProcessor`, `OrderPlaceCommandProcessor`,
  `OrderLifecycleCommandProcessor`, `ExecutionCommandProcessor`,
  `ExecutionLifecycleCommandProcessor`) turn an unsuccessful pipeline into an unsuccessful
  `ProcessorResult`. Four of them first rethrow a `ConcurrencyFailureException`
  (`PipelineResults.rethrowConcurrencyFailure`). The create processor rethrows nothing.
- `CommandDispatcher` logs an unsuccessful result as `REFUSED`.
- On Kafka, `CommandListener.handle` acknowledges every refusal and counts it as
  `oms.commands.consumed{outcome="refused"}`. On REST, `CommandController` answers `400`.

So a fill whose `PersistExecutionTask` or `PublishExecutionEventTask` fails on a cancelled
statement, a full disk, a mapping bug or a `NullPointerException` is recorded as REFUSED and its
offset is committed. It is not retried and not dead-lettered. The trade happened at the venue and
the OMS has dropped it, with a WARN line as the only sign. A REST caller gets `400` for a server
fault and has no reason to retry.

The Kafka error policy is bypassed. `ErrorClassifier` (oms-kafka-errors) says that an unavailable
database is retried for `kafka.error-policy.retry-for` and a programming error is dead-lettered at
once. Today it only sees exceptions thrown outside a task: decoding, the tree lock, the
dispatcher's flush.

Evidence:

- `PipelineResultsTest.otherFailuresAreLeftToTheCaller` pins that failures other than a concurrency
  failure are not rethrown, and no caller acts on them.
- `kafka-messaging.md` rule 4 ("Refusals are answers, not failures") and the table in
  `exception-handling.md` ("Processor returns an unsuccessful result … acknowledged") describe the
  acknowledgement without saying that a fault takes the same path.
- The finding was reasoned from the code. It was not reproduced end to end.

The same failure is also logged three times at ERROR (R-18): by the task that catches and wraps it,
by `TaskOrchestrator.executeTask` with the stack trace, and by the processor (`Task failed: …`).
`ExecutionCommandProcessor` writes that third ERROR line for a plain refusal as well.

If nothing changes, the first database hiccup under load drops fills without a dead letter, and the
review's later tickets (alerts on refused commands, the load run) measure a path that hides faults.

## What Changes

- A failed task result now has one of two meanings, and the processors tell them apart:
  - a **refusal**: a result with a message and no exception, or a result that carries a
    `DuplicateCommandException`. It is handled as today;
  - a **fault**: a result that carries any other exception. Every processor throws it on.
- A fault on a Kafka command leaves the listener as an exception. The existing error policy then
  applies: a cause that can pass is retried for `kafka.error-policy.retry-for` and then
  dead-lettered to `<command topic>.oms-core.DLT`; a programming error is dead-lettered at once.
  The record is not acknowledged before that, and it counts as
  `oms.commands.consumed{outcome="failed"}`, not `refused`.
- A fault on a REST command answers `500` with problem type `urn:oms:error:internal`, not `400`.
- A fault is logged in the command log as `FAILED`, not `REFUSED`.
- `OrderCreateCommandProcessor` rethrows a concurrency failure, as the other four processors do, so
  a create answers `409` with `retryable: true` (REST) or is retried (Kafka).
- A create whose insert violates a constraint other than the unique `(session_id, cl_ord_id)` is a
  fault. Today `PersistOrderTask` reports every integrity violation as "Duplicate order".
- One failure writes one ERROR event, from `TaskOrchestrator`, with the stack trace. The tasks no
  longer catch, log and wrap an exception, and the processors no longer log it again. A refusal
  writes no ERROR event.
- What does not change: every refusal (reason text, `400`/`404`/`409` answers, acknowledgement on
  Kafka, the `REFUSED` row), the handling of duplicates, the unbounded retry of concurrency
  failures, pipeline and task names, the `oms.pipeline`/`oms.task` metrics and spans, the error
  classification table, and every Kafka message and `order_events` row of an applied command.
- No **BREAKING** change to a contract. Callers see a different answer only where a fault was
  reported as a refusal: REST clients (oms-ui, mission-control) get `500` in place of `400`, and
  operators see a dead letter or a retry in place of a silent acknowledgement.

## Scope

### In scope

- The five command pipelines of oms-core and their processors.
- One shared helper next to `PipelineResults.rethrowConcurrencyFailure` that decides refusal or
  fault, used by every processor.
- Removing the catch-log-wrap blocks from the tasks (`PersistOrderTask`, `PublishOrderEventTask`,
  `PersistExecutionTask`, `UpdateOrderTask`, `PublishExecutionEventTask`, `ProjectTask`) and the
  processors' repeated failure lines.
- A review of every place a task throws: a site that a well-formed command on a valid order can
  reach becomes a refusal result with its current message; a site that guards an invariant stays a
  fault. The design lists each site and its class.
- Tests: the listener test the goal names, one per processor, a REST test, and an integration test
  that shows a retried fill is applied once and a programming error reaches the dead-letter topic.
- Knowledge base: the pages listed under Impact.

### Out of scope

- What happens to a **refused** venue fact (a fill on an order that is not LIVE, an overfill). It
  stays acknowledged here; SPEC-0135 (R-5) decides.
- Holding later commands of a key behind a dead letter (SPEC-0149, R-7).
- Where the REFUSED or FAILED command-log row is written (SPEC-0137, R-2), and its payload
  (SPEC-0146, R-9).
- Lock, statement and connection timeouts (SPEC-0136, R-4).
- Alerts on refused or failed commands (SPEC-0140, R-15).
- INFO-level log volume, the fact lines and the MDC (SPEC-0141, R-23 and R-13). This ticket changes
  only ERROR lines of a failed task.
- The error classification table and the retry settings in oms-kafka-errors and `application.yml`.
- Exceptions thrown outside a pipeline (decoding, `TreeLock`, an order that is not found before the
  pipeline starts): they already reach the error policy.
- The `TaskOrchestrator` contract that a pipeline run returns a result. The orchestrator still
  returns results; the processors decide.

## Acceptance Criteria

- **AC-1** — Given a decoded `ExecutionCreateCmd` and a dispatch in which a pipeline task throws
  `QueryTimeoutException`, when `CommandListener.handle` processes the record, then the exception
  leaves the listener (the record is not acknowledged),
  `oms.commands.consumed{type="ExecutionCreateCmd",outcome="failed"}` increases by 1 and
  `outcome="refused"` does not increase.
- **AC-2** — Given each of the five command processors and a task in its pipeline that fails with
  an exception that is neither a `ConcurrencyFailureException` nor a `DuplicateCommandException`,
  when the processor runs, then it throws with that exception in the cause chain and returns no
  `ProcessorResult`.
- **AC-3** — Given an `OrderCreateCmd` whose pipeline fails with a `ConcurrencyFailureException`,
  when `OrderCreateCommandProcessor` runs, then that exception is rethrown, and the same create over
  REST answers `409` with `retryable: true`.
- **AC-4** — Given oms-core with Kafka and PostgreSQL, a LIVE order and a fill command for it whose
  pipeline fails once on a transient database exception, when the record is consumed and
  redelivered by the error policy, then the fill is applied exactly once: one execution row, one
  fill event at the order's next version, one outbox message per topic for it, and the command log
  holds a `FAILED` row for the first attempt and an `APPLIED` row for the second.
- **AC-5** — Given oms-core with Kafka and PostgreSQL and a fill command whose pipeline fails on a
  `NullPointerException`, when the record is consumed, then it arrives on
  `<command topic>.oms-core.DLT` without a retry, no execution row, event or outbox row exists for
  it, the command log holds a `FAILED` row and no `REFUSED` row for it, and a later command on the
  same partition is still applied.
- **AC-6** — Given a command posted to the command API and a pipeline task that throws an exception
  other than a concurrency failure or a duplicate command, when the request is answered, then the
  status is `500` with problem type `urn:oms:error:internal`, and nothing of the command is
  persisted except its `FAILED` command-log row.
- **AC-7** — Given commands that a task refuses without an exception (a fill on an order that is
  not LIVE, an overfill, a repeated `execId`, an `expectedVersion` mismatch, a repeated
  `(sessionId, clOrdId)`) and a command refused through a `DuplicateCommandException`, when they
  are processed, then the outcome is as before this ticket: the processor returns an unsuccessful
  result with the same reason text, Kafka acknowledges and counts `refused`, REST answers the same
  `400` or `409`, and the command log row is `REFUSED`.
- **AC-8** — Given an `OrderCreateCmd` whose order insert fails on an integrity violation that is
  not the unique `(session_id, cl_ord_id)`, when the create pipeline runs, then the result is a
  fault (the processor throws), not a refusal with the reason "Duplicate order".
- **AC-9** — Given a pipeline run by a processor in which one task throws, when the log output of
  the task, `TaskOrchestrator` and the processor is captured, then it holds exactly one ERROR
  event, written by `TaskOrchestrator` with the exception attached; and given a run in which a task
  refuses without an exception, then it holds no ERROR event.

## Impact

| Area | Impact |
|---|---|
| Modules | oms-core, oms-knowledge-base (as recorded on the ticket) |
| Contracts (OpenAPI / Avro) | none. `500` is what the command API already answers for a failure outside a task |
| Data (tables, migrations) | none. `command_log` gets `FAILED` rows where it got `REFUSED` rows; no schema change |
| Events / Kafka topics | no new topic or schema. More records can reach the existing `<command topic>.oms-core.DLT`, and a partition waits while a fault is retried (up to `kafka.error-policy.retry-for`, 2 minutes by default) |
| Consumers (oms-ui, downstream) | oms-ui and mission-control receive `500` in place of `400` when a command hits a server fault. Operators: dead letters and the dead-letter alert now fire for faults that were silent |
| Knowledge base | `framework/task-orchestrator.md` (refusal and fault, the error-handling example), `framework/exception-handling.md` (the Kafka outcome table), `architecture/patterns/kafka-messaging.md` (rule 4), `architecture/patterns/transaction-handling.md` (refusal and failure), `architecture/technical-debt/technical-debt-register.md` if R-1 is listed there, and `log.md` |

## Open Questions

- [resolved] Which exceptions thrown inside a task are refusals? → assumption: only
  `DuplicateCommandException`, as the goal says. The other throw sites found in the five pipelines
  sit behind a validation task and guard an invariant ("Invalid state transition", "placeQty would
  fall below zero", "No execution … on order", a cancel-state transition that is not allowed). They
  become faults. If the design finds one that a well-formed command can reach, that task returns a
  refusal result with the same message, so callers see no change.
- [resolved] What does REST answer for a fault whose cause is a type `GlobalExceptionHandler` maps
  to `4xx` elsewhere (`IllegalArgumentException` → `400`, `DataIntegrityViolationException` →
  `409`, `StateTransitionException` → `409`)? → assumption: `500`. Inside a task these are faults
  of the server, not of the request. A concurrency failure keeps `409` with `retryable: true`.
- [resolved] Does the classification table in oms-kafka-errors change? → assumption: no. A fault is
  classified by its cause chain as any other listener failure. A fault that the table calls
  retryable but that cannot pass (an invariant violation) is retried for the window and then
  dead-lettered; the design may raise such a violation as a type the table already dead-letters at
  once, without changing the table.
- [resolved] Should `500` be added to the responses of `oms-cmd-api.yml`? → assumption: not in this
  ticket. The answer exists today for failures outside a task and is not listed either; listing it
  is additive and can be done with SPEC-0145, which changes that contract anyway.
- [deferred] A database outage longer than the retry window dead-letters every command that
  arrives during it, fills included, where today they are acknowledged as refused. → safe to
  defer: a dead letter keeps the record and can be redriven, which is the purpose of this ticket;
  the order of redriven commands is SPEC-0149.
