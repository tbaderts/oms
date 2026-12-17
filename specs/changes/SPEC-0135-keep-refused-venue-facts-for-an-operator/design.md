# Design — SPEC-0135: Keep refused venue facts for an operator

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

How a refused command ends today, over Kafka:

- `oms-core/src/main/java/org/example/oms/config/CommandListener.java` decodes the record and
  calls `CommandDispatcher.dispatch`. For any outcome that is not `Applied` it writes one WARN
  line, counts `oms.commands.consumed{outcome="refused"}` and returns, so the container commits
  the offset.
- `oms-core/src/main/java/org/example/oms/service/command/CommandDispatcher.java` marks the
  command's transaction rollback-only and writes the `REFUSED` command-log row on its own
  (`CommandLogWriter`). The row has the reason, not the payload.
- An exception leaving the listener goes to `commandErrorHandler` in
  `oms-core/src/main/java/org/example/oms/config/KafkaConsumerConfig.java`. Its back-off function
  decides per failure: a concurrency failure is retried without end, a not-retryable one
  (`ErrorClassifier`) gets no retry, the rest are retried for `kafka.error-policy.retry-for`. Then
  the `DeadLetterPublishingRecoverer` writes the record's original bytes to
  `<command topic>.oms-core.DLT`, with the `kafka_dlt-*` headers, and counts
  `kafka.dead.letters{service, topic, side, exception}`, where `exception` is the simple name of
  the root cause.
- Every command type is declared once in
  `oms-core/src/main/java/org/example/oms/service/command/CommandRegistrations.java`, as a
  `CommandType` with its attributes (model, Avro record, order id, handler, REST problem type,
  roles). `roles` is required by the builder, so no type is declared without it (SPEC-0098).
- A repeat is recognised in two ways. `DeduplicateCommandTask` refuses a `commandId` the order
  already applied and marks the context duplicate; that reaches the listener as
  `CommandDispatch.Refused.duplicate`. `PersistExecutionTask` refuses a fill whose
  `(orderId, execId)` is stored, with `Execution already applied: …`, but as a plain refusal, and
  only as the sixth task of the fill pipeline. A repeated fill on an order that is FILLED by now is
  therefore refused earlier, by `ValidateExecutionTask`, with `Order must be in LIVE state`.
- A fill for an order that does not exist is not a refusal: `ExecutionCommandProcessor.lockOrder`
  throws `IllegalArgumentException`, which is dead-lettered at once already.

The operator's tools exist: `DeadLetterReader` and the oms-ui Dead letters view (SPEC-0075), the
redrive `POST /api/command/admin/dead-letters/{topic}/records/{partition}/{offset}/redrive`
(`CommandRedriveService`, SPEC-0099) and the alert rule `oms-dead-letters` (SPEC-0100).

Closest example: SPEC-0134, which made a task fault leave the processor as an exception so that
the same error handler retries or dead-letters it. This change is its sibling for a refusal.

Read: `architecture/patterns/kafka-messaging.md`, `framework/exception-handling.md`,
`framework/task-orchestrator.md`, `infrastructure/observability.md`,
`domain/interfaces/command-api.md` (Redrive).

## Approach

Four small changes in oms-core, no new component.

```mermaid
sequenceDiagram
    participant K as command topic
    participant L as CommandListener
    participant D as CommandDispatcher
    participant E as commandErrorHandler
    participant T as command DLT
    K->>L: ExecutionCreateCmd (order is EXP)
    L->>D: dispatch
    D-->>L: Refused (not a repeat); REFUSED row written
    L->>L: type is KEPT: count refused, throw VenueFactRefusedException
    L-->>E: exception
    E->>T: original bytes + reason, no retry
    E-->>K: offset committed
```

1. **The decision per type.** A new enum `RefusalPolicy { FINAL, KEPT }` in
   `org.example.oms.service.command`. `CommandType.Builder` gets `refusal(RefusalPolicy)`, required
   like `roles` (the constructor fails with `refusal of <type>` when it is missing), and
   `CommandType.refusal()`. `CommandRegistry` gets `boolean keepsRefusal(Command)`. Each of the
   fifteen entries in `CommandRegistrations` states it: `KEPT` for `OrderAcceptCmd`,
   `ExecutionCreateCmd`, `OrderRejectCmd`, `OrderCancelCmd`, `OrderCancelRejectCmd` and
   `OrderReplaceCmd`; `FINAL` for the other nine.
2. **The listener throws for a kept refusal.** In `CommandListener.handle`, when the outcome is a
   `Refused` that is not a repeat and `commandRegistry.keepsRefusal(cmd)`, the listener counts
   `refused` and throws the new `org.example.oms.config.VenueFactRefusedException` (type, order id,
   command id, reason; message `<type> refused: <reason>`; no cause). It is thrown after the
   dispatch has returned, so the command's transaction is over and the `REFUSED` row is written.
   The listener's catch block lets it pass without counting `failed`. Every other outcome is
   handled as today.
3. **The error handler dead-letters it at once.** `CommandBackOffs` gets
   `keptRefusal(Throwable)`, which finds the exception through the container's wrapper, and its
   `backOffFor` takes the no-retry back-off as a third argument and returns it for a kept refusal,
   before the concurrency check. `commandErrorHandler` passes its existing `noRetry`. The destination function of the recoverer writes, for a kept refusal,
   one WARN line in place of its ERROR line:
   `<type> refused, kept for an operator on <dlt topic>: orderId=…, commandId=…, reason=… (from <topic>-<partition> offset <offset>)`.
   The metric call is unchanged; the root cause of the failure is the new exception, so the tag is
   `exception="VenueFactRefusedException"`.
4. **A repeated fill is recognised before validation.** A new task
   `DeduplicateExecutionTask` (`service/execution/tasks`, sibling of `DeduplicateCommandTask`) runs
   second in `ExecutionCommandProcessor.pipeline()`, after `deduplicateCommandTask`. When the
   fill's `(orderId, execId)` is stored it refuses with the existing text
   `Execution already applied: orderId=…, execId=…` and calls the new
   `OrderTaskContext.markAlreadyApplied(message)`. It skips a fill without `orderId` or `execId`;
   `ValidateExecutionTask` names the missing field. `PersistExecutionTask` loses its lookup: the
   check moves, it is not done twice, and the unique constraint on `(order_id, exec_id)` stays as
   the net. The flag travels as `ProcessorResult.alreadyApplied` and
   `CommandDispatch.Refused.alreadyApplied`; `Refused.isRepeat()` is `duplicate || alreadyApplied`.

Mapping to the proposal's What Changes:

| What changes | Where |
|---|---|
| Every type states final or kept | 1 |
| A kept refusal over Kafka is dead-lettered at once with key, value and reason | 2, 3; the recoverer copies key and value and writes the message header |
| A repeat stays final | 2 (`isRepeat`), 4 |
| Dead letters view and Redrive work on it | nothing to build: the dead letter has the headers `CommandRedriveService` requires (`kafka_dlt-original-topic`) |
| `oms-dead-letters` fires, the counter tells it apart | 3 |
| `REFUSED` row and `refused` count stay | 2 |

REST is not touched: `CommandController` reads `duplicate` and `notFound` only, so a repeated
`execId` still answers 400.

## Contract Changes

None — no OpenAPI path or schema and no Avro record changes. The dead letter carries the standard
`kafka_dlt-*` headers and `dlt-source`, `dlt-service`, as every dead letter of the command consumer.

## Data & Persistence

None — no table, column or migration. The unique constraint on `executions (order_id, exec_id)`
and the lookup `ExecutionRepository.existsByOrderIdAndExecId` exist; the lookup is called from the
new task instead of `PersistExecutionTask`, once per fill as before, and under the order's row lock
as before (the processor locks the tree before the pipeline runs).

## Events & Messaging

- No new topic and no change to `order_events` or the outbox. A refused command changes nothing, so
  it appends no event (P-05 is about applied changes).
- `<command topic>.oms-core.DLT` receives one more kind of record: a refused venue fact. Written by
  the container's existing `DeadLetterPublishingRecoverer` through the existing `deadLetterTemplate`
  (SPEC-0077), to the partition number of the source record. Headers: `kafka_dlt-exception-message`
  contains `<type> refused: <reason>`, `kafka_dlt-exception-cause-fqcn` is
  `org.example.oms.config.VenueFactRefusedException`, plus original topic, partition, offset and
  timestamp.
- Idempotency: a repeat of an applied fact is acknowledged (step 4 and `duplicate`). A fact that
  was refused is not a repeat when it comes again, by redelivery or by redrive: it is dispatched
  again and, if still refused, dead-lettered again. That is the second dead letter of AC-6 and the
  double dead letter the proposal names for a stop between the dead letter and the offset commit.
- Ordering: the partition moves on after the dead letter, as for every dead letter. Later commands
  of the same order are applied or refused on their own; SPEC-0149 is the ticket for holding them.
- If the dead-letter topic refuses the record, the recoverer throws, the record is delivered again
  and refused again (one more `REFUSED` row), until the dead letter is written. This is the
  existing behaviour for every dead letter.

## Domain, State & Orchestration

- No state transition is added or changed, and no validation rule.
- The fill pipeline becomes: `deduplicateCommandTask`, **`deduplicateExecutionTask`**,
  `checkExpectedVersionTask`, `validateExecutionTask`, `calculateOrderQuantitiesTask`,
  `determineOrderStateTask`, `persistExecutionTask`, `updateOrderTask`,
  `publishExecutionEventTask`, `projectTask`, `rippleToParentTask`.
- One refusal reason changes, on both entry paths: a fill whose `execId` is stored is now always
  refused with `Execution already applied: …`. Before, it got that reason only when the order was
  still LIVE and the quantity still fitted; otherwise `Order must be in LIVE state …`, the overfill
  text or the expected-version text. On REST the status (400) and the shape (`CommandResult`,
  `FAILED`) are unchanged; only the message of this case differs. The proposal's AC-5 is amended to
  say so (see decision D3).
- Error responses: none new. `VenueFactRefusedException` never reaches REST; only the listener
  throws it.

## Alternatives & Decisions

- **D1 — Dead-letter through the container's error handler, by throwing.** Alternative: the
  listener writes the dead letter itself with `deadLetterTemplate` and returns. Rejected: it would
  repeat what the recoverer does (headers, partition, metric, what happens when the dead-letter
  topic refuses the record) and put a `KafkaTemplate` into the listener. Throwing reuses one tested
  path. The cost: the consumer span of a kept refusal is marked as an error, which is acceptable
  for a record that ends on the dead-letter topic.
- **D2 — A required attribute on `CommandType`, not a set of class names in the listener.**
  The registry is where a type's attributes are declared (SPEC-0106), and a required builder call
  means a new command type cannot be added without the decision. Rejected: deriving it from the
  role `VENUE`. The roles say who may call REST; `OrderExpireCmd` shows the two can differ once a
  venue reports expiries.
- **D3 — Refuse a repeated fill early, with its true reason.** Alternatives: (a) keep the
  check where it is and let the processor look the `execId` up again after a refusal. Rejected:
  after `PersistExecutionTask` has saved the fill in the same transaction, the lookup finds this
  very fill and would call a later refusal a repeat. (b) An early task that only sets a flag and
  lets the later tasks refuse as today. Rejected: the command log would say
  `Order must be in LIVE state` for a fill that was acknowledged, and an operator could not tell
  why it was not kept. The early refusal changes the reason text of that case on REST too, so the
  proposal's AC-5 and AC-4 are amended and approved again. The 409 for a repeated `execId` stays
  with SPEC-0145: `alreadyApplied` is a flag of its own, and `CommandController` does not read it.
- **D4 — No retry.** A refusal is the outcome of the business rules on the order's current state,
  read under its lock. Retrying for the retry window would hold the partition for two minutes to
  get the same answer. What can change the answer is another command (a redriven accept), and that
  is the operator's redrive.
- **D5 — The WARN line is written where the record is routed**, in the recoverer's destination
  function, because that is where the topic, partition and offset are known. The MDC ids are gone
  there, so the line carries `orderId` and `commandId` itself. The listener writes no second line
  for a kept refusal.
- **D6 — `VenueFactRefusedException` lives in `org.example.oms.config`**, next to
  `UndecodableCommandException`: the listener throws it and `CommandBackOffs` reads it, both in
  that package. It is not added to `ErrorClassifier` in oms-kafka-errors; the classification is
  oms-core's own, like the concurrency back-off.
- No new dependency and no build change (P-17).

## Risks & Mitigations

- **Alert noise from repeats without a stable id.** A venue adapter that resends a lifecycle
  answer under a new `commandId`, or with none, is refused by the state precondition, not as a
  repeat, and is now dead-lettered. oms-exchange-simulator derives the `commandId` of a reject,
  cancel, cancel reject and replace from the event it answers, so those redeliveries are repeats.
  The Kafka pattern page states the rule for adapters. The local stack shows no refused venue
  command in seven days.
  - *Corrected after the independent review (2026-12-17):* this paragraph first said the simulator
    derives the id of every answer. It does not for accepts and fills, which carry a fresh UUID
    (`CommandHeaders`). A replayed fill is still a repeat, by its `execId`. A replayed order event
    yields a second accept under a new id, which is refused by the order's state and is now
    dead-lettered and raises `oms-dead-letters`. That needs the simulator to see an order event
    twice (a restart before its offset commit). Not mitigated in this ticket; SPEC-0151 gives the
    accept a derived id. The pattern page and the runbook say so.
- **A repeat is decided by the id alone** (found by the review). A fill that reuses a stored
  `execId` with another quantity or price is acknowledged as already applied, as it was refused
  before; and a `commandId` reused for another order of the same tree is acknowledged as a
  duplicate when the ripple to the client order meets it. Both need a sender that breaks the id
  rules; the pattern page states the rules. Not changed here.
- **A venue that keeps working an order the OMS expired** produces one dead letter per fill. That
  is the case the ticket exists for; the alert stays firing while it lasts.
- **Existing tests that pin the old behaviour** for a kept type:
  `CommandListenerTest#refusedLifecycleCommand_isAcknowledged` and
  `#eachRegisteredType_isMappedWithItsHeaderAndCounted` (unit), and
  `CommandLogKafkaIntegrationTest#refusedKafkaCommandIsAcknowledgedAndLogged` (an
  `OrderCancelRejectCmd`). They are changed to a final type or to a repeat, keeping what they
  prove; the full `check` shows any other.
  - The full `check` showed two more: `ExpectedVersionIntegrationTest#staleVersionIsRefusedOverKafka`
    sends a stale fill and asserted no dead letter; a fill is a venue fact, so it now asserts one.
    `PipelineTracingIntegrationTest` lists the fill pipeline's task spans and gains
    `DeduplicateExecutionTask`.
- **A later refusal mistaken for a repeat.** Avoided by D3: the lookup runs before anything is
  written.
- **Throughput.** One lookup per fill, as before; it only runs earlier. No extra statement on the
  applied path.
- **Retention.** A dead letter lives for the broker's retention (seven days); named in the
  proposal, and the runbook says so.

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | `VenueFactRefusalIntegrationTest#fillOnAnExpiredOrderIsDeadLetteredAtOnce` (new, extends `AbstractFillFlowIntegrationTest`) | Order expired by `OrderExpireCmd`; fill sent on the command topic; one DLT record for the key with the original value bytes and a message containing `Order must be in LIVE state`; no execution row, event count unchanged; one `REFUSED` row for the fill (one attempt); a sentinel command sent after it is applied before the retry window has passed |
| AC-2 | integration | `VenueFactRefusalIntegrationTest#overfillIsDeadLettered` | LIVE order of 100, fill of 150: one DLT record with `exceed orderQty`; `cumQty` unchanged |
| AC-3 | unit + integration | `CommandListenerTest#refusalIsKeptExactlyForVenueFacts` (parameterized over the fifteen registered records); `KafkaConsumerConfigTest#keptRefusalIsNotRetried`; end to end, added after the review: `VenueFactRefusalIntegrationTest#refusedLifecycleFactsOfTheVenueAreDeadLettered` (accept, reject, cancel, cancel reject and replace on an expired order: five dead letters, five `REFUSED` rows) and, for a final type, `CommandLogKafkaIntegrationTest#refusedKafkaCommandIsAcknowledgedAndLogged` (no dead letter) | With a non-repeat `Refused`, `handle` throws `VenueFactRefusedException` for the six kept types and returns for the nine others; `CommandBackOffs.backOffFor` gives that exception, wrapped as the container wraps it, the no-retry back-off |
| AC-4 | integration + unit | `VenueFactRefusalIntegrationTest#repeatsAreAcknowledged`; `DeduplicateExecutionTaskTest`; `CommandListenerTest#repeatOfAKeptTypeIsAcknowledged` | Applied fill sent again with the same `commandId`, and with a new `commandId` after the order is FILLED: both `REFUSED` (the second with `Execution already applied`), no DLT record, one execution |
| AC-5 | integration + web-mvc | `VenueFactRefusalIntegrationTest#restRefusalIsAnsweredAndNotDeadLettered`; existing `CommandControllerWebMvcTest` refusal tests, unchanged | Fill on an expired order over REST: 400 `CommandResult` `FAILED` with the reason; no DLT record |
| AC-6 | integration | `VenueFactRefusalIntegrationTest#redriveAppliesOnceTheCauseIsGone`, `#redriveWhileStillRefusedIsDeadLetteredAgain` | Fill on an UNACK order is dead-lettered; after the accept, the redrive endpoint answers 200 and the fill is applied once (`APPLIED`, one execution, `cumQty`); redriven while UNACK: a second DLT record |
| AC-7 | integration | `VenueFactRefusalIntegrationTest#fillOnAnExpiredOrderIsDeadLetteredAtOnce` (counters) | `kafka.dead.letters{exception="VenueFactRefusedException", side="consumer", topic}` +1, `oms.commands.consumed{type="ExecutionCreateCmd", outcome="refused"}` +1, `outcome="failed"` +0 |
| AC-8 | integration | `AlertRuleEvaluationTest#rulesFireOnlyWhenTheirThresholdIsCrossed`, with a new case in `src/test/resources/alerting/rule-tests.yml` | A `kafka_dead_letters` series of oms-core with `exception="VenueFactRefusedException"` that grows makes `oms_dead_letters` fire for `service_name="oms-core"`, `topic="commands"` |
| AC-9 | integration | `VenueFactRefusalIntegrationTest#oneWarnLineAndNoError` (Logback list appender on the root logger) | Exactly one WARN event that contains the type, the order id, the reason and the DLT topic; no ERROR event that names the order, and none from `org.example.oms.config` or `org.springframework.kafka` |

Also changed or added: `CommandRegistryTest` for the required `refusal` attribute, and the tests named
under Risks. `PersistExecutionTask` has no unit test of its own; the lookup that moved out of it is
tested in `DeduplicateExecutionTaskTest`.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | n/a | No contract changes |
| P-02 | Specification before code, generated models only | n/a | No API or message model changes |
| P-03 | Never edit generated code | comply | Nothing under `build/generated` is touched |
| P-04 | Contracts evolve compatibly | n/a | No contract changes |
| P-05 | Every state change is recorded in the event log | comply | A refusal changes no state; an applied redrive appends its event through the unchanged pipeline (AC-6) |
| P-06 | Kafka only through the transactional outbox | comply | The dead letter is written by the container's existing recoverer and `deadLetterTemplate` (SPEC-0077); no `KafkaTemplate` is added to a service, processor or the listener |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | Repeats (`commandId`, `execId`) are acknowledged, tested in AC-4; the `execId` lookup runs under the order lock, the unique constraint stays |
| P-09 | Commands and queries stay separate | comply | Command path only |
| P-10 | State transitions go through the state machine and task pipeline | comply | No transition changes; the repeat check is a pipeline task |
| P-11 | Layering and conventions | comply | Attribute on `CommandType` as SPEC-0106 and SPEC-0098 did; new task as a sibling of `DeduplicateCommandTask`; constructor injection |
| P-12 | Jackson 3 only | n/a | No JSON code |
| P-13 | Errors and validation follow the framework specs | comply | No exception is swallowed; `exception-handling.md` gets the new Kafka outcome; REST errors unchanged |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Test Strategy above; tests are written before the code of each task |
| P-15 | Observability | comply | WARN line with type, `orderId`, `commandId`, reason and target; `kafka.dead.letters` tagged `VenueFactRefusedException`; `oms.commands.consumed` unchanged |
| P-16 | Security | comply | No secret, no new endpoint; redrive stays an `oms-ops` action |
| P-17 | Simplicity and dependencies | comply | No dependency or build change; reuses the error handler, the dead-letter topic, the screen, the redrive and the alert |
| P-18 | Modules build standalone | comply | Only oms-core and the knowledge base change; `./gradlew check` in oms-core |
| P-19 | Documentation follows behaviour | comply | Pages below |

## Knowledge Base Updates

- `architecture/patterns/kafka-messaging.md`: rule 4 (a refusal is acknowledged, except a venue
  fact, which is kept), the final-or-kept table, the registry attribute, and the rule that a venue
  adapter sends a stable `commandId` and `execId`.
- `framework/exception-handling.md`: the Kafka outcome table gets the kept refusal; the refusal
  row says which types it still covers.
- `infrastructure/observability.md`: runbook `oms-dead-letters` gets the refused-fact case (how to
  recognise it, redrive after the cause is gone, book it outside the OMS otherwise, seven days).
- `domain/concepts/execution-reporting.md`: the new second pipeline step and what happens to a
  refused fill, where the page describes the pipeline.
- `framework/task-orchestrator.md`: only if it lists the fill pipeline's tasks.
- Further pages that described the old behaviour, found while updating the pages above and by the review:
  `capabilities/execution-processing.md`, `FR-017`, `FR-050`, `NFR-005`, `UC-002`, `UC-005`,
  `capabilities/order-acceptance.md`, `capabilities/order-expiry-and-close.md`,
  `domain/model/execution.md`, `domain/model/command-log.md`, `domain/model/order-state.md`,
  `domain/interfaces/command-api.md`, `domain/interfaces/message-api.md`,
  `architecture/concepts/target-architecture.md` and its figure `02-command-transaction.svg`.
- `log.md`: entry for the change; R-5 of the architecture review closed.
