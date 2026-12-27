# Design — SPEC-0141: Log one fact line per command

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

All paths are under `oms-core/src/main/java/org/example/` unless they start with another folder.

- **Every command passes `oms/service/command/CommandDispatcher.dispatch(command, origin)`**: REST
  (`oms/api/CommandController`), Kafka (`oms/config/CommandListener`) and the schedulers
  (`oms/service/endofday/OrderExpiryService`). It runs the command's transaction, and knows the
  outcome once the transaction has ended: `CommandDispatch.Applied` (order id, event version),
  `Refused` (reason, `isRepeat()`), `Unsupported`, or an exception that it rethrows.
- **What the processors return.** `oms/service/ProcessorResult` has the order after the command
  for a create and a fill only, and the execution for a fill. `CommandRegistrations` turns it into
  the `CommandDispatch`.
- **Who logs today.** For one fill over Kafka, at INFO:
  - `CommandListener`: `New command: <the whole Avro record>` and `Processed … from Kafka`;
  - the processor: `Processing execution report`, `Pipeline execution completed`;
  - `common/orchestration/TaskOrchestrator`: `Starting pipeline execution`,
    `Pipeline execution completed`, `Task … skipped`;
  - one line from each task (`oms/service/**/tasks`, `oms/service/tree`);
  - `OrderEventAppender`: `Recorded <event> v<n> - …`, one per event, so two for a fill of a
    market order under a client order;
  - `MessagePublisher`: `Published … to <topic>-<partition> at offset …`, one per message.
- **Refusals** are logged at WARN by the task that refuses, by the processor
  (`…Pipeline refused …, rolled back`), and by the entry point (`Command refused`, `… refused`).
- **Faults.** `TaskOrchestrator` logs `Task … failed` at ERROR with the stack trace. The exception
  then leaves the dispatcher as a `PipelineFaultException`. REST logs it again in
  `GlobalExceptionHandler` (`Unexpected error`, with the stack trace); the expiry job logs it again
  with the stack trace.
- **Concurrency failures** (lock timeout, deadlock, optimistic conflict) are recognised by
  `CommandBackOffs.isConcurrencyFailure`. Inside a task they are logged as an ERROR with a stack
  trace, like any fault. The Kafka retry listener in `KafkaConsumerConfig` adds a WARN per attempt
  and an ERROR when the retries are used up.
- **MDC.** `CommandListener` sets `commandId` and `correlationId` and removes them. Nothing sets
  `orderId` or the command type. The OTLP log export carries the MDC as attributes; the console
  pattern prints `commandId` and `correlationId` in its correlation block.
- **The command as JSON.** The command models are Jackson-polymorphic on the property `type`
  (`org.example.common.model.cmd.Command`). The Kafka listener converts the Avro record to the
  same model (`toCommand`) before it dispatches.
- **Nothing in this repository matches on the lines that go away**: the scripts in
  `oms-core/scripts`, the Grafana dashboards and alert rules, and mission control were searched
  for their texts.

Closest example: SPEC-0134 and SPEC-0137, which made the dispatcher the one place a command's
outcome is decided and recorded. This change makes it the one place the outcome is logged.
Read: `oms-knowledge-base/architecture/patterns/logging-and-tracing.md`,
`infrastructure/observability.md` (Logs).

## Approach

### 1. The dispatcher logs the outcome, once

`CommandDispatcher.dispatch` logs one line when the command's transaction has ended, with its own
logger. Fields are `key=value`, in a fixed order, values without quotes.

| Outcome | Level | Line |
|---|---|---|
| applied | INFO | `<Type> applied: orderId=<id> version=<event version> <facts>` |
| refused | WARN | `<Type> refused: orderId=<id or -> reason=<reason>` |
| repeat (`Refused.isRepeat()`) | INFO | `<Type> repeated: orderId=<id> commandId=<id or -> reason=<reason>` |
| unsupported type | WARN | `<Type> refused: orderId=<id or -> reason=<message>` |
| concurrency failure | WARN, no stack trace | `<Type> lost to a concurrent command: orderId=<id or -> cause=<exception class>: <message>` |
| any other exception | ERROR, with the stack trace | `<Type> failed: orderId=<id or -> cause=<reason of the command log row>` |

- **Applied** is logged after the transaction has committed, so the line exists only for a change
  that is stored.
- **Every exception that leaves `dispatch`** is logged there, also one from the transaction
  itself (no connection, a failed commit). `CommandBackOffs.isConcurrencyFailure` decides between
  the last two rows.
- **The facts** of an applied command, from a new `CommandFacts` (package
  `oms/service/command`), which builds them from the `ProcessorResult`:

  | Command | Facts |
  |---|---|
  | `OrderCreateCmd` | `account symbol side orderQty ordType price state` |
  | `ExecutionCreateCmd` | `execId lastQty lastPx cumQty leavesQty state` |
  | a replace (request, venue replace) | `state orderQty price`, and `pendingOrderQty pendingPrice` when set |
  | `OrderPlaceCmd` | `state placeQty marketOrderId` |
  | bust, whack, correction | `execId action cumQty leavesQty state` |
  | every other command | `state` |

  A value that is null prints as `-`. Decimals print with `toPlainString()`.
- `CommandDispatch.Applied` gains a last component `String facts`. The constructor with today's
  five components stays and passes an empty string, so existing callers and tests compile.
- `ProcessorResult.order` is set by all five processors (today: create and fill), from the order
  their pipeline saved. `CommandRegistrations` passes `CommandFacts.of(command, result)` to
  `Applied`.

### 2. The MDC

A small `CommandMdc` (package `oms/service/command`) with
`static Scope open(String commandType, String commandId, String correlationId, String orderId)`.
`Scope.close()` puts back the four values that were there before, or removes the keys.

- `dispatch` opens the scope first and closes it last, in a `try`-with-resources around
  everything it does, the outcome line included.
- The keys are `commandType`, `commandId`, `correlationId` and `orderId`. A null value is not put.
- `orderId` is the order the command names (`commandRegistry.orderIdOf`). A create names none:
  `AssignOrderIdTask` calls `CommandMdc.orderId(id)` when it assigns one, and the dispatcher sets
  it from the outcome before the outcome line.
- `CommandListener` no longer touches the MDC.

### 3. The payload logger

- A logger named `oms.command.payload`, used by the dispatcher inside the MDC scope, before the
  transaction: `payload.debug(json)`, where the message is the command serialised by the
  application's `JsonMapper` (the one that reads the command API's request body). Nothing else is
  in the message, so the line parses as JSON and has the command's `type` property.
- It is guarded by `payload.isDebugEnabled()`, so nothing is serialised at the default level.
- `application.yml` sets `logging.level.oms.command.payload: ${OMS_COMMAND_PAYLOAD_LOG:INFO}`.
  The root `docker-compose.yml` sets `OMS_COMMAND_PAYLOAD_LOG: DEBUG` on `oms-core`.
- It logs every dispatched command: REST, Kafka and scheduler commands alike.
- In Loki the lines are found with the attribute `logger_name` (or the scope name the OTLP export
  gives; the knowledge-base page states the query that works) and filtered with the MDC
  attributes.

### 4. Lines that go away or move to DEBUG

| Where | Line | Becomes |
|---|---|---|
| `CommandController` | `Received command: …` | removed (the payload logger) |
| `CommandController` | `Command refused: …` (three places) | removed (the dispatcher's WARN) |
| `CommandListener` | `New command: …`, `Processed … from Kafka`, `… refused` | removed |
| the five processors | `Processing …`, `Pipeline execution completed …` | DEBUG |
| the five processors | `…Pipeline refused …, rolled back` (WARN) | DEBUG |
| `TaskOrchestrator` | `Starting pipeline execution`, `Pipeline execution completed`, `Task … skipped` | DEBUG |
| `TaskOrchestrator` | `Pipeline stopped due to task failure` (WARN) | DEBUG |
| `TaskOrchestrator` | `Task … failed` and `Pipeline … failed outside its tasks` (ERROR with stack trace) | DEBUG, message only |
| the tasks in `oms/service/command/tasks`, `execution/tasks`, `lifecycle/tasks`, `place/tasks`, `tree`, and `PreTradeLimitService` | every INFO and WARN line | DEBUG |
| `OrderEventAppender` | `Recorded …` | DEBUG |
| `MessagePublisher` | `Published …` | DEBUG |
| `OrderExpiryService` | `Expiry of order … refused`, `… lost to a concurrent command`, `… failed` | DEBUG, without the stack trace; its summary line stays |
| `KafkaConsumerConfig` retry listener | `… conflicted with a concurrent command (attempt n); retrying` (WARN) | DEBUG; its ERROR when the retries are used up stays |
| `GlobalExceptionHandler` | `Unexpected error` (ERROR with stack trace), `Concurrent modification`, `Constraint violation` (WARN) | DEBUG when the exception came out of a dispatch, unchanged otherwise |

- `CommandController` marks the request when `dispatch` throws
  (`request.setAttribute("oms.command.logged", true)`, then rethrows); `GlobalExceptionHandler`
  reads the mark. A request that fails before the dispatch (validation, authorization) is not
  marked and is logged as today.
- **Lines of the error policy stay**: the record kept for an operator, the record routed to the
  dead-letter topic, the conflict that is still there after the last attempt. They say what became
  of a Kafka record, once per record, and are not counted as command-path lines.
- **Lines about the system stay**: the relay's warnings on a failed publish or a timed-out drain,
  `CommandLogWriter`'s ERROR when a command-log row cannot be written, the schedulers' summaries.

Mapping of the proposal's What Changes: the INFO, WARN, repeat, ERROR and concurrency lines →
part 1; the lines that move to DEBUG → part 4; the payload logger → part 3; the MDC → part 2; the
pattern's correlation block → unchanged (`application.yml`, `logging.pattern.correlation`).

## Contract Changes

None — no API or schema changes. The log lines are not a contract of the OMS; their format is
documented in the knowledge base.

## Data & Persistence

None — nothing is stored differently. The command log and the event log are unchanged.

## Events & Messaging

None — no event, message or topic changes. The Kafka listener still throws
`VenueFactRefusedException` for a kept refusal and still counts `oms.commands.consumed`.

## Domain, State & Orchestration

None — no state transition, validation rule or answer changes. REST status codes and problem
bodies are the same; only who logs is different.

## Alternatives & Decisions

- **D1 — One line per command, logged by the dispatcher.** Alternative: keep
  `OrderEventAppender`'s `Recorded …` line as the fact and add fields to it. Rejected: it is one
  line per event, so a fill under a client order logs two; it knows nothing of refusals and
  faults; and it is logged before the commit.
- **D2 — The facts travel as a string on `Applied`.** Alternatives: the dispatcher reloads the
  order to read them (a query per command), or the processors log the line themselves (five
  places, before the commit). The processors already hold the saved order.
- **D3 — The dispatcher logs the fault; the entry points do not log it again.** Alternative: each
  entry point logs its own fault line, as REST and the expiry job do today. Rejected: the MDC is
  gone by then, there are three formats, and the Kafka path has none of its own.
- **D4 — A request attribute tells `GlobalExceptionHandler` that the fault is logged.**
  Alternatives: wrap the exception in a marker type (it would change what the entry points map
  to status codes and what the Kafka error policy classifies), or a thread-local (it has to be
  cleared). The attribute lives and dies with the request.
- **D5 — A concurrency failure is a WARN per attempt, and the error policy's ERROR when it gives
  up stays.** This is the proposal's resolved question. The per-attempt WARN of the retry listener
  moves to DEBUG, since the dispatcher's line says the same with the ids.
- **D6 — The payload line is the bare JSON.** Alternative: a prefix such as `payload=`. Rejected:
  AC-9 wants the message to parse, and a tool can then post it unchanged. The command type and the
  ids are in the JSON and in the MDC.
- **D7 — The payload logger has a name of its own, not the dispatcher's class.** So it is switched
  on without the dispatcher's DEBUG lines, and found in Loki by name.
- **D8 — Step lines go to DEBUG, they are not deleted.** They are what a developer switches on for
  one package when a pipeline misbehaves.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| An INFO or WARN line on the command path is missed | `CommandLogLinesIntegrationTest#aFullLifecycleLogsOneLinePerCommand` runs create, accept, partial and full fill, cancel and replace requests, placement with ripple, bust and correction, and expiry, and counts the INFO-and-above lines of the command-path loggers against the number of commands |
| A fault is logged nowhere, because an entry point stopped logging it | Every exception leaving `dispatch` is logged there (part 1); the tests for AC-5 and AC-6 run over REST, Kafka and the expiry job |
| A REST error outside a dispatch loses its ERROR line | The handler's lines change only for a marked request; a new `GlobalExceptionHandlerTest` has a case for an unmarked one |
| The payload line leaks account data in production | Off by default; the compose stack is a development stack. The proposal defers masking |
| MDC keys leak to the next command on a pooled thread | The scope restores the previous values in `close()`; AC-8's test runs two commands on one thread |
| Someone's Loki search for a removed line finds nothing | The knowledge-base pages list the new lines and the removed ones |
| Other tickets change the same classes (SPEC-0145, SPEC-0146, SPEC-0150 touch the dispatcher and the controller) | The change in the dispatcher is one wrapper around `dispatch`; the ticket is implemented in the oms-core lane, one at a time |

## Test Strategy

Log lines are captured with a Logback `ListAppender` on the command-path loggers, in a test helper
`CommandPathLog`: `org.example.oms.api.CommandController`, `org.example.oms.api.GlobalExceptionHandler`,
`org.example.oms.config.CommandListener`, `org.example.oms.service` (which covers the dispatcher,
the processors, the tasks, the appender, the publisher, the relay and the expiry service),
`org.example.common.orchestration` and `oms.command.payload`. It exposes the events with their
level, message, MDC and throwable. Integration tests extend
`AbstractKafkaPostgresIntegrationTest`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | unit + integration | `CommandFactsTest#createNamesAccountSymbolSideAndQuantity` (new); `CommandLogLinesIntegrationTest#anAcceptedCreateLogsOneInfoLine` (new) | After a MARKET create over REST has committed: one event at INFO or above, at INFO, from the dispatcher, with the type, order id, version, account, symbol, side and quantity |
| AC-2 | unit + integration | `CommandFactsTest#fillNamesExecIdQuantitiesAndState` (new); `CommandLogLinesIntegrationTest#anAppliedFillOverKafkaLogsOneInfoLine` (new) | After the fill's messages are published: one event at INFO or above, with order id, `execId`, `lastQty`, `lastPx`, `cumQty`, `leavesQty` and state |
| AC-3 | unit + integration | `CommandDispatcherTest#aRefusalLogsOneWarnWithItsReason` (new); `CommandLogLinesIntegrationTest#aRefusedCommandLogsOneWarn` (new, over REST and over Kafka) | One WARN with the reason, no INFO and no ERROR |
| AC-4 | integration | `CommandLogLinesIntegrationTest#aRepeatedFillLogsOneInfoLine` (new) | One INFO line with `repeated`, no WARN and no ERROR |
| AC-5 | unit + integration | `CommandDispatcherTest#aFaultLogsOneErrorWithItsStackTrace` (new); `CommandLogLinesIntegrationTest#aTaskThatThrowsLogsOneError` (new, over REST and over Kafka, with a task replaced by one that throws `NullPointerException`) | One ERROR event, and exactly one captured event has a throwable |
| AC-6 | unit + integration | `CommandDispatcherTest#aConcurrencyFailureLogsOneWarnWithoutStackTrace` (new); `CommandLogLinesIntegrationTest#aLockTimeoutThatIsRetriedLogsOneWarn` (new, with the order's row locked by a second connection, as `LockTimeoutIntegrationTest` does) | Per failed attempt one WARN without a throwable and no ERROR |
| AC-7 | integration | `CommandLogLinesIntegrationTest#everyLineOfADispatchCarriesTheIds` (new; REST, Kafka and `OrderExpiryService`, with the command-path loggers at DEBUG) | Every captured event of each dispatch has `commandType` and `orderId` in its MDC (for a create: from the id's assignment on), and `commandId` and `correlationId` when the command has them |
| AC-8 | unit | `CommandMdcTest#closingRestoresWhatWasThere` (new); `CommandDispatcherTest#theNextCommandOnTheThreadStartsWithoutTheFirstOnesIds` (new) | After a dispatch none of the four keys is in the MDC; a nested scope puts the outer values back |
| AC-9 | integration | `CommandPayloadLogIntegrationTest#thePayloadLineReplaysAsTheSameCommand` (new, REST create and Kafka accept) | With `oms.command.payload` at DEBUG, one line per command whose message parses as JSON; posted to `/api/command/execute` after the tables are emptied, it is accepted, and the resulting order equals the first one in its business fields |
| AC-10 | integration | `CommandPayloadLogIntegrationTest#noPayloadAtTheDefaultLevel` (new) | With the default level, no captured line contains the create's `clOrdId` or account |
| (sweep) | integration | `CommandLogLinesIntegrationTest#aFullLifecycleLogsOneLinePerCommand` (new) | Over a whole lifecycle the INFO-and-above lines equal the number of commands sent |
| (unmarked) | web-mvc | `GlobalExceptionHandlerTest#anErrorOutsideADispatchIsStillLoggedAtError` (new class) | A failing query request logs `Unexpected error` at ERROR |

Existing tests that assert removed lines are adapted: `CommandListenerTest`,
`CommandListenerKafkaIntegrationTest`, `TaskOrchestratorObservationTest` and `RedriveAuditTest`
use captured output and are checked for the texts in part 4.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract involved |
| P-02 | Specification before code, generated models only | n/a | No API or model changes |
| P-03 | Never edit generated code | n/a | No generated code touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | n/a | No state change is added or removed; the event log is untouched |
| P-06 | Kafka only through the transactional outbox | n/a | Nothing is published differently |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | Retry and deduplication are unchanged; a repeat and a retried conflict each get a line that names them as such |
| P-09 | Commands and queries stay separate | n/a | No API changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changes |
| P-11 | Layering and conventions | comply | Logging of the outcome in the dispatcher, where the outcome is decided; helpers in `oms/service/command` |
| P-12 | Jackson 3 only | comply | The payload is written with the application's `tools.jackson` `JsonMapper` |
| P-13 | Errors and validation follow the framework specs | comply | No answer changes; a fault is still rethrown to the entry point, which answers or retries it as today |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above, written before the lines change |
| P-15 | Observability | comply | This is the change: one fact line per command with ids in the MDC; metrics and spans are untouched |
| P-16 | Security | comply | Payloads are off by default and no longer at INFO; no secret is logged. The command models carry no credentials |
| P-17 | Simplicity and dependencies | comply | No dependency; two small helpers and one wrapper in the dispatcher |
| P-18 | Modules build standalone | comply | Only oms-core and the root compose file change |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/architecture/patterns/logging-and-tracing.md` — the outcome lines and their
  formats, the levels (what is INFO, WARN, ERROR and DEBUG on the command path), the MDC keys and
  who sets them, the payload logger and how a line is replayed, and the rule for new code: a task
  logs at DEBUG, the dispatcher logs the outcome.
- `oms-knowledge-base/infrastructure/observability.md` (Logs) — the Loki queries for a command's
  lines by `orderId`, `commandId` and `commandType`, for the payload lines, and the switch
  `OMS_COMMAND_PAYLOAD_LOG`.
- `oms-knowledge-base/log.md` — R-23 and R-13 closed.
- Outside the knowledge base: `oms-core/README.md` where it lists environment variables, and the
  root `docker-compose.yml`.
