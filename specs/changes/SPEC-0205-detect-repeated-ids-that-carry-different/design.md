# Design — SPEC-0205: Detect repeated ids that carry different content

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

Java paths are below `oms-core/src/main/java/org/omslab/core/`. This comes from reading the code; nothing was run.

**Two tasks recognise a repeat**, both under the order tree's lock and before anything is validated:

- `service/lifecycle/tasks/DeduplicateCommandTask` asks `existsByOrderIdAndCommandId` on `order_events`. All four pipelines
  for commands on an existing order use it: lifecycle, fill, placement, and bust/whack/correction.
- `service/execution/tasks/DeduplicateExecutionTask` asks `existsByOrderIdAndExecId` on `executions`. Only fills use it.

**What happens to the refusal is already right for this ticket.** `CommandDispatch.Refused.isRepeat()` decides it:

| | `isRepeat()` | not a repeat |
|---|---|---|
| Kafka (`config/CommandListener`) | acknowledged | a venue fact is dead-lettered at once and holds its tree; a request is acknowledged |
| REST (`api/CommandController`) | 409 `duplicate-command` | 400 |
| Dispatcher's log line | INFO `repeated` | WARN `refused` |

So a conflict only has to stop being marked as a repeat, and needs its own answer over REST.

**What there is to compare with.** `order_events.command` stores the command of every event as JSON. `executions` stores
`last_qty` and `last_px`; a bust or correction changes only the status of the row (`Execution.recordReversal`), so the original
values stay. Both REST and Avro limit quantities and prices to 8 decimals, as the columns do, so nothing is rounded on the way.

**A third way to lose a fill**, not named in the proposal. A command that changes a related order stores its `commandId` on that
order's event too, for example a fill of a market order on its client order. If the client order already has the id from another
command, the lookup on the market order finds nothing, the insert violates `uq_order_events_order_id_command_id`, and
`PipelineResults.isDuplicate` reports a duplicate. `idempotence.md` warns of it: "the whole command is refused as a duplicate,
and a venue's fact is lost". It is the defect of this ticket's goal, so it is fixed here.

**Closest example:** SPEC-0135, which told a repeated fill from other refused fills (`markAlreadyApplied`, `alreadyApplied` in
`ProcessorResult` and `CommandDispatch.Refused`).

Knowledge-base pages read: `architecture/concepts/idempotence.md`, `architecture/patterns/kafka-messaging.md`,
`framework/exception-handling.md`, `domain/interfaces/command-api.md`, `infrastructure/observability.md`, FR-010, FR-017, FR-068, NFR-001.

## Approach

When an id is found, compare the content. Equal: a repeat, as today. Different: a **conflict**, which is a refusal that is not a repeat.

```mermaid
flowchart TD
  C[command on an order] --> I{"commandId on this order?"}
  I -- yes --> S{"same content as the stored command?"}
  S -- "yes, or unreadable (a fill: only if it is stored)" --> R[repeat, as today]
  S -- no --> X[conflict]
  I -- no --> F{"fill with a stored execId?"}
  F -- yes --> Q{"same lastQty and lastPx?"}
  Q -- yes --> R
  Q -- no --> X
  F -- no --> N[validated and applied as today]
  N -- "commandId already on another order of the tree" --> X
  X --> K["Kafka: venue fact dead-lettered and tree held; request acknowledged"]
  X --> H["REST: 409 conflicting-repeat"]
```

### What is compared

| Found by | Compared | Not compared |
|---|---|---|
| `execId` | `lastQty`, `lastPx` of the stored execution | everything else |
| `commandId`, both are fills | `execution.orderId`, `execId`, `lastQty`, `lastPx` | every other field of the execution |
| `commandId`, all other cases | `type`, and every field that is not in the next column | `apiVersion`, `commandId`, `correlationId`, `causationId`, `sentAt`, `expectedOrderVersion`, `text`, `transactTime` |

- Numbers are compared by value, so 100 equals 100.00. A missing field equals a field that is null.
- `producer` is in the Kafka header only and never reaches the stored command.
- If the types differ, the reason names only the types.

### Classes

| Class | Change |
|---|---|
| `service/command/CommandContent` (new, `@Component`, `ObjectMapper`) | `Optional<String> difference(String storedJson, Command repeated)`: empty for the same content, else the differing fields with both values, such as `lastQty 50 -> 60`. Both sides are written to and read from JSON the same way, with decimals as `BigDecimal`. A stored command that is empty, is not a JSON object or has no `type` counts as the same, with a WARN that names the `commandId` |
| `service/RepeatConflict` (new record) | `idName` (`commandId` or `execId`), `id`, `reason` |
| `model/OrderTaskContext` | `markConflict(RepeatConflict)`: a validation failure that sets neither `duplicateCommand` nor `alreadyApplied` |
| `repository/OrderEventRepository` | `Optional<String> findCommandJson(orderId, commandId)` replaces `existsByOrderIdAndCommandId`, which has no other user |
| `DeduplicateCommandTask` | Uses `findCommandJson` and `CommandContent`; marks a duplicate or a conflict |
| `DeduplicateExecutionTask` | Uses the existing `findByOrderIdAndExecId` and `compareTo`; marks already applied or a conflict. A missing value in the new fill differs from a stored one |
| `service/PipelineResults` | `refused(result, context, orderId, fallback)` returns a `ProcessorResult` builder with `duplicate`, `alreadyApplied`, `conflict`, `orderId` and `errorMessage` set. A `DuplicateCommandException` about an order other than `orderId` is a conflict (see below) |
| The four processors (`ExecutionCommandProcessor`, `ExecutionLifecycleCommandProcessor`, `OrderPlaceCommandProcessor`, `OrderLifecycleCommandProcessor`) | Build their refused result with it, instead of four copies of the same lines. `OrderCreateCommandProcessor` stays as it is |
| `service/ProcessorResult`, `CommandDispatch.Refused` | A nullable `conflict`. `isRepeat()` is unchanged and false for a conflict; the existing constructors of `Refused` stay |
| `service/command/CommandRegistrations` | Passes `conflict` on |
| `api/CommandController` | A case for a conflict, before `isRepeat()`, throws the new `service/ConflictingRepeatException` |
| `api/GlobalExceptionHandler` | Answers it with the 409 below |

`CommandListener`, the error handler, `HeldKeys` and the dispatcher need no change.

The new query reads the JSON as text and not the entity, as `findSnapshots` does, so that a command this build cannot map does not
fail the lookup:

```sql
SELECT coalesce(cast(e.command AS text), '') FROM order_events e WHERE e.order_id = :orderId AND e.command_id = :commandId
```

### The id is on another order of the tree

The unique key reports only that the id exists, and the transaction can read nothing after the violation. Nothing has to be
compared, though: a command that was applied has its id on an event of the order it names. The lookup on that order found none,
under the tree's lock. So the other order got the id from a different command.

- Exception about **another** order than the command names: a conflict.
- Exception about **the same** order: a race of two copies, a repeat as today. The tree lock should prevent it.

### Reasons

- `commandId <id> was already applied to order <orderId> with other content: lastQty 50 -> 60`
- `commandId <id> was already applied to order <orderId> with other content: type OrderCancelRequestCmd -> OrderCancelCmd`
- `commandId <id> was already used by another command on order <other orderId>`
- `execId <id> was already applied to order <orderId> with other content: lastPx 170 -> 171`

The reason goes to the command log, the WARN line, the dead letter's exception message and the REST `detail`. Each has the first
value from the OMS and the second from the message.

### Proposal to design

| What changes | Where |
|---|---|
| A true repeat is handled as today | the "same content" branch of both tasks |
| A conflicting venue fact over Kafka is dead-lettered | not marked as a repeat, so `CommandListener` throws `VenueFactRefusedException` |
| A conflict over REST gets its own problem type | `CommandController`, `GlobalExceptionHandler` |
| A conflicting request over Kafka is refused and acknowledged | `RefusalPolicy.FINAL`, as every refused request |

## Contract Changes

`oms-contracts/src/main/openapi/oms-cmd-api.yml`, the 409 of `POST /execute`. Only the description changes, so it is additive and no
generated class changes:

```yaml
        '409':
          description: >-
            Conflict, as Problem+JSON. Either the order already applied this command, by its commandId
            or, for a fill, by its execId (type urn:oms:error:duplicate-command), or that id was already
            used with other content, and this command was not applied (type
            urn:oms:error:conflicting-repeat, with orderId and the repeated commandId or execId), or the
            order changed concurrently and the command can be retried (type
            urn:oms:error:concurrent-modification), or the order's tree is held behind a dead-lettered
            command until an operator has redriven it (type urn:oms:error:key-held, with orderId and
            heldBehind).
```

The description of `commandId` in `Command` gets one sentence: an id that comes again with other content is refused as a conflict.

An answer:

```json
{
  "type": "urn:oms:error:conflicting-repeat",
  "title": "Conflicting Repeat",
  "status": 409,
  "detail": "execId E-1 was already applied to order ORD-1 with other content: lastQty 50 -> 60",
  "orderId": "ORD-1",
  "execId": "E-1",
  "timestamp": "2027-01-02T10:00:00Z"
}
```

It has either `commandId` or `execId`, whichever was repeated. A sender that treated every 409 `duplicate-command` as "applied" now
sees another type when the command was not applied. That is the purpose of the change. Avro: none.

## Data & Persistence

None — the stored command and the execution row hold what is compared. The new query has the same predicate as the lookup it
replaces and uses `idx_order_events_order_id_command_id`. It returns a row only when the id is found, so a normal command costs the same.

## Events & Messaging

- **No new event, message or topic.** A conflict is refused before anything is written; one found by the unique key rolls back.
- **`commands.oms-core.DLT`** now also gets conflicting venue facts, with the cause `VenueFactRefusedException`. The existing
  counter `kafka.dead.letters` and the alert `oms-venue-fact-refused` cover them.
- **The tree is held**, as for every refused venue fact. A redrive of a conflict is refused again, so the operator books it
  outside the OMS and releases the hold by hand, as the runbook says for facts that can never be applied.
- **While the tree is held, a true repeat is held too**, as today.

## Domain, State & Orchestration

No state transition and no pipeline order changes: `DeduplicateCommandTask` still runs before `DeduplicateExecutionTask`, and both before
`CheckExpectedOrderVersionTask`. If a fill repeats both ids with another quantity, the reason therefore names the `commandId`.

| Case | REST | Kafka |
|---|---|---|
| Same id, same content | 409 `duplicate-command` | acknowledged |
| Same id, other content, venue fact | 409 `conflicting-repeat` | dead-lettered, tree held |
| Same id, other content, any other command | 409 `conflicting-repeat` | refused, acknowledged |

Placements, busts, whacks and corrections also get this 409 for a conflict, and not their usual 400 problem.

Two cases stay as they are:
- A correction whose own `execId` already exists under a new `commandId` is refused by `ValidateExecutionLifecycleTask`.
- A create is recognised by its `clOrdId` alone.

## Alternatives & Decisions

- **Decision 1: `text` and `transactTime` are not business fields.** AC-5 says "other business fields" without a list. The proposal
  already excludes times and texts for fills, and the same reason holds for the other commands: a venue may word a resend differently.
  Rejected: comparing them, because a changed reject text would then hold a whole order tree.
- **Decision 2: ignore a fixed list of fields; compare all others.** Rejected: a list of business fields per command type. A
  field added later would silently not be compared. Fills are the exception, because the proposal fixes their fields and an execution
  carries many descriptive ones.
- **Decision 3: compare the stored JSON.** Rejected: a content hash in a new column, which needs a migration, cannot say what differs,
  and breaks when the ignored fields change. Rejected: the generated `equals`, which compares `sentAt` and the scale of decimals.
- **Decision 4: a conflict is its own value next to `duplicate` and `alreadyApplied`.** Rejected: replacing the three by one
  enum. It is cleaner, but it changes every caller and test of a working path.
- **Decision 5: an id found on another order of the tree is a conflict.** It goes slightly beyond the wording of the criteria, but it is
  the same loss of a real fill. Rejected: a lookup on the client order for every command. It costs a query per fill, and it would
  refuse commands that are applied today because they do not touch the client order.
- **Decision 6: one problem type for both ids.** Rejected: one per id; the extra field says which id it was.
- **Changed during implementation (code review): a stored fill is a repeat under any `commandId`.** A fill that is booked with the same
  `execId`, quantity and price, but arrives under the `commandId` of another command, would have been a conflict and held its tree, although
  nothing is missing. `DeduplicateCommandTask` now looks up the execution before it marks a conflict. The same lookup makes a fill that
  is not stored a conflict when the stored command cannot be read, as the proposal says that a fill is not affected by that. Rejected: running
  `DeduplicateExecutionTask` first, which would change the pipeline order and the reason of every ordinary repeat.

No dependency or build change.

## Risks & Mitigations

- **A true repeat is taken for a conflict, which holds an order tree.** This is the main risk. It is contained by the ignored
  fields, comparison by value, and the unreadable command counting as a repeat (a fill: only if it is stored). `CommandContentTest` covers every command type, and an
  integration test sends a fill over REST and again over Kafka, where the numbers have another scale.
- **Senders that reuse ids today.** The simulator builds `commandId` from the order, the kind of answer and the version, or from the
  `execId`; the scheduled jobs from step, order and day. Neither reuses an id for other content, apart from the simulator after a
  crash, which the proposal defers.
- **A hold that only manual SQL can end.** That is so for every refused venue fact (TD-30), and SPEC-0203 adds the release. This
  ticket can make such holds a little more frequent.
- **Existing tests expect the old behaviour.** Found so far, all to be changed in this ticket:

| Test | Today |
|---|---|
| `DuplicateCommandIntegrationTest#duplicateFillCommandIdOverRestIs409` | new `execId`, same `commandId`: duplicate |
| `CommandLogKafkaIntegrationTest#duplicateFillCommandIdOnKafkaIsAcknowledged` | the same over Kafka; its sentinel fill is on the same order, which will be held |
| `EventSourcingIntegrationTest#fillWithRepeatedCommandId_isRefusedAsDuplicate` | the same on the processor |
| `ExchangeWorkflowIntegrationTest#duplicateCommandId_overKafka_isAcknowledgedNotDeadLettered` | sends a cancel under the id of a cancel request, with the sentinel under the same key |
| `OrderLifecycleIntegrationTest#duplicateCommandId_isRefusedOverRestAndLeavesOrderUnchanged` | the same over REST |
| `ExecutionBustIntegrationTest#redeliveredCommandIsADuplicate` | the "repeat" busts another execution |
| `DuplicateCommandIntegrationTest#commandIdConstraintRaceIsTheSame409`, `OrderLifecycleCommandProcessorTest`, `DeduplicateExecutionTaskTest` | stub the `exists…` lookups that are replaced |

## Test Strategy

Each new integration test of AC-1 and AC-2 is run before the fix, to show that the fill is acknowledged today.
`ConflictingRepeatIntegrationTest` is new, with Kafka, modelled on `VenueFactRefusalIntegrationTest`.

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | integration | ConflictingRepeatIntegrationTest#sameExecIdWithOtherQuantityOrPriceIsDeadLettered | For another `lastQty` and for another `lastPx`: one dead letter with cause `VenueFactRefusedException`, one attempt, reason with `execId` and both values, a row in `held_command_keys` |
| AC-1 | unit | DeduplicateExecutionTaskTest#refusesAnotherQuantityOrPriceAsAConflict | Conflict on `execId`, neither duplicate nor already applied; also for a missing value |
| AC-2 | integration | ConflictingRepeatIntegrationTest#newExecIdUnderAUsedCommandIdIsDeadLettered | As AC-1, the reason names the `commandId`; no second execution |
| AC-2 | integration | ConflictingRepeatIntegrationTest#fillWhoseCommandIdIsOnTheClientOrderIsDeadLettered | Fill of a market order under an id that its client order used: dead-lettered, both orders unchanged |
| AC-2 | unit | PipelineResultsTest#anIdOnAnotherOrderIsAConflict | Exception about another order: conflict; about the same order: duplicate |
| AC-3 | integration | ConflictingRepeatIntegrationTest#sameFillAtAnotherScaleIsAcknowledged | Applied over REST with 100, then over Kafka with the same and with a new `commandId`: `REFUSED` rows, no dead letter, no hold, one execution |
| AC-3 | unit | DeduplicateExecutionTaskTest#refusesTheSameFillAtAnotherScaleAsAlreadyApplied | 100 and 100.00 are a repeat |
| AC-3 | integration | ConflictingRepeatIntegrationTest#storedFillUnderTheCommandIdOfAnotherFillIsAcknowledged | A booked fill under another fill's `commandId`: acknowledged, no dead letter, no hold |
| AC-2, AC-3 | unit | DeduplicateCommandTaskTest | Under a used `commandId`, a fill that is not stored, or stored with another quantity, is a conflict, also when the stored command cannot be read; a stored one is a repeat |
| AC-4 | integration | ConflictingRepeatIntegrationTest#originalFillAfterABustOrCorrectionIsAcknowledged | For a bust and for a correction: same and new `commandId` are acknowledged, no dead letter, no hold |
| AC-5 | integration | ConflictingRepeatIntegrationTest#venueFactUnderAUsedCommandIdIsDeadLettered | A cancel reject under the id of the accept: dead-lettered and held, reason names both types |
| AC-5 | integration | ConflictingRepeatIntegrationTest#requestWithOtherContentIsRefusedAndAcknowledged | A replace request with another price: `REFUSED` with "other content", no dead letter, no hold |
| AC-5, AC-6 | unit | CommandContentTest#differences | For every type: each business field alone differs; the ignored fields, null against absent and another scale do not; an unreadable stored command counts as the same and logs a WARN |
| AC-6 | integration | ConflictingRepeatIntegrationTest#otherHeaderValuesAreARepeat | Same command with other `sentAt`, `correlationId`, `causationId`, `producer` and `expectedOrderVersion`: acknowledged, no dead letter |
| AC-7 | integration | DuplicateCommandIntegrationTest#conflictsOverRestAre409ConflictingRepeat | The cases of AC-1, AC-2 and AC-5: status, type, `orderId` and the repeated id; nothing dead-lettered |
| AC-7 | integration | DuplicateCommandIntegrationTest#repeatedLifecycleCommandIs409 (existing), CommandIdRequiredIntegrationTest#aRepeatedFillAnswers409 (existing) | True repeats keep `duplicate-command` |
| AC-7 | web-mvc, unit | CommandControllerWebMvcTest#conflictingRepeatIs409, GlobalExceptionHandlerTest#aConflictingRepeatIsItsOwnProblem | The exact problem body for each id |
| AC-8 | integration | asserted in every conflict test of ConflictingRepeatIntegrationTest and DuplicateCommandIntegrationTest | Order version, executions, events and outbox as before; a `REFUSED` row with the reason |

The adapted tests from the table above run too. Afterwards `spec verify` runs the whole suite.

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The OpenAPI text changes in `oms-contracts` only |
| P-02 | Specification before code, generated models only | comply | The contract is the first task; no model is hand-written |
| P-03 | Never edit generated code | comply | No generated code touched |
| P-04 | Contracts evolve compatibly | comply | Additive: one more problem type under an existing 409 |
| P-05 | Every state change is recorded in the event log | comply | A conflict changes no state; it has a command-log row |
| P-06 | Kafka only through the transactional outbox | comply | No new publishing; dead letters go through the existing error handler |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | The unique keys stay the guarantee; the comparison runs under the tree lock |
| P-09 | Commands and queries stay separate | comply | Only the command path changes |
| P-10 | State transitions go through the state machine and task pipeline | comply | The check stays in the two existing tasks; no transition changes |
| P-11 | Layering and conventions | comply | Follows SPEC-0135; constructor injection |
| P-12 | Jackson 3 only | comply | `CommandContent` uses `tools.jackson.databind` |
| P-13 | Errors and validation follow the framework specs | comply | RFC 7807 problem; the unreadable command is logged and not swallowed |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | See Test Strategy; both fill cases are reproduced before the fix |
| P-15 | Observability | comply | One WARN line with `orderId` and the reason; existing metric and alert |
| P-16 | Security | comply | The query uses parameters. The reason shows a value of an earlier command on the same order to a caller who may send commands for it. Such a caller may lack read access to the account: commands do not check it yet (TD-34) |
| P-17 | Simplicity and dependencies | comply | Two small classes and one exception; four copies of the refusal code become one; no dependency |
| P-18 | Modules build standalone | comply | `spec verify` builds the consumers of `oms-contracts` too |
| P-19 | Documentation follows behaviour | comply | See Knowledge Base Updates |

## Knowledge Base Updates

All below `oms-knowledge-base/`:

- `architecture/concepts/idempotence.md`: what is compared, the answers to a conflict, the id used twice in a tree; the known gap
  "Only the id is compared" goes.
- `capabilities/functional-requirements/FR-010-deduplicate-lifecycle-commands.md`: refused "whatever its type" becomes repeat or conflict.
- `capabilities/functional-requirements/FR-017-reject-duplicate-execution.md`: the quantity and price are compared.
- `capabilities/functional-requirements/FR-068-keep-refused-venue-facts-for-an-operator.md`: a conflicting repeat is kept.
- `capabilities/non-functional-requirements/NFR-001-idempotent-command-handling.md`: the description of the tests.
- `architecture/patterns/kafka-messaging.md`: a conflicting venue fact is dead-lettered.
- `domain/interfaces/command-api.md` and `framework/exception-handling.md`: the new problem type and what to do about it.
- `domain/concepts/execution-reporting.md`: the two deduplication steps.
- `framework/task-orchestrator.md`: the deduplication task marks a conflict as well as a repeat.
- `infrastructure/observability.md`: in the runbook of a refused venue fact, how to recognise and settle a conflict.
- `architecture/context/exchange-simulator.md`: a replayed fill number with another quantity is a conflict.
- `framework/event-log.md`, `framework/validation-engine.md` and `domain/interfaces/message-api.md`: a used id is a repeat or a conflict.
- `log.md`: an entry for the ticket.
