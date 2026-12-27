# Design — SPEC-0145: Require command ids on the REST command API

> **Stage 2 of 3 — how.** Concrete enough that the plan can be written without re-reading the
> code, and checked line by line against the architecture policies. Write "None — <reason>" for a
> section that genuinely does not apply.

## Context

- **The contract.** In `oms-contracts/src/main/openapi/oms-cmd-api.yml` the base schema `Command`
  declares `commandId` (`maxLength: 64`) and requires only `type`. Each of the 15 command types
  is `allOf: [Command, { required: […], properties: … }]`.
- **What the generator does with a required inherited property** (tried on a copy of
  oms-contracts): with `commandId` added to a subtype's `required`, the generated subclass gets it
  as a constructor argument, but no `@NotNull` is written, because the getter is inherited from
  `Command`. Bean validation therefore does not refuse a missing `commandId`.
- **REST.** `CommandController#executeCommand(@Valid Command command)` validates, authorizes and
  dispatches. A validation failure is a `MethodArgumentNotValidException`, answered by
  `GlobalExceptionHandler` with `400`, `urn:oms:error:validation-failed`, `OMS-VAL-002` and
  `errors` keyed by field.
- **Repeats.**
  - `DeduplicateCommandTask` refuses a `commandId` the order already applied; a concurrent repeat
    is caught by the unique key on `(order_id, command_id)`. Both give
    `CommandDispatch.Refused(duplicate = true)`, which the controller turns into
    `DuplicateCommandException`: `409`, `urn:oms:error:duplicate-command`. A command without a
    `commandId` is not checked.
  - `DeduplicateExecutionTask` refuses a fill whose `(orderId, execId)` is stored, with
    `Refused(alreadyApplied = true)`. `Refused.isRepeat()` is true for both kinds. The Kafka
    listener acknowledges every repeat; the controller answers `alreadyApplied` with `400`.
- **Correlation id.** `OrderEventAppender` copies `command.getCorrelationId()` to the event and
  to the ORDER and EXECUTION outbox rows; it is `null` when the caller sent none. The outbox
  row's `aggregateId` is the order's root order id, or its own id when it has no root. The
  published messages have no correlation id field.
- **Clients.** oms-ui, mission control and the smoke-test scripts post only `OrderCreateCmd`.
  The request templates post lifecycle commands: `tools/api-templates/lifecycle.http` (the accept
  and the fill have no `commandId`) and `oms-core/rest.http` (the fill has none).
- Existing tests: `CommandModelValidationTest`, `CommandControllerWebMvcTest`,
  `LifecycleCommandsContractTest` (reads the contract from
  `/META-INF/oms-contracts/openapi/oms-cmd-api.yml`).

Closest example: SPEC-0046, which introduced the `commandId` and its `409`.

## Approach

### 1. The contract

`commandId` is added to `required` in the second part of every command schema except
`OrderCreateCmd` (Contract Changes). The `409` response of `POST /command/execute` describes the
repeated fill.

Generated code: the 14 subclasses get `commandId` as a constructor argument. Callers of those
constructors are found by the compiler and pass the id (`CommandModelValidationTest` is one).

### 2. Refusing a missing `commandId` on REST

New class `org.example.oms.api.CommandIdRequiredValidator`, a Spring
`org.springframework.validation.Validator`:

```java
public boolean supports(Class<?> type) { return Command.class.isAssignableFrom(type); }

public void validate(Object target, Errors errors) {
    Command command = (Command) target;
    if (!(command instanceof OrderCreateCmd) && isBlank(command.getCommandId())) {
        errors.rejectValue("commandId", "NotBlank", "must not be blank");
    }
}
```

`CommandController` registers it for its request body:

```java
@InitBinder
void commandRules(WebDataBinder binder) {
    if (binder.getTarget() instanceof Command) {
        binder.addValidators(commandIdRequired);
    }
}
```

- Spring runs it together with bean validation when it resolves the `@Valid` argument, so a
  missing id is one more field error of the same `MethodArgumentNotValidException`. The answer is
  the existing `400` with `errors: { "commandId": ["must not be blank"] }` (AC-1).
- It runs before the method body, so nothing is authorized, dispatched or logged for such a
  command, as for every validation failure today.
- A blank `commandId` counts as missing.
- The exemption is one type. A test compares the validator with the contract's `required` lists,
  so the two cannot drift (Test Strategy).
- Kafka and commands the OMS starts itself do not pass the controller and are not affected.

### 3. A repeated fill answers `409`

In `CommandController` the first refusal case becomes `refused.isRepeat()`:

```java
case CommandDispatch.Refused refused when refused.isRepeat() ->
        throw new DuplicateCommandException(refused.orderId(), refused.commandId(),
                refused.alreadyApplied() ? refused.reason() : null);
```

- `DuplicateCommandException` gets an optional detail. `GlobalExceptionHandler` uses it as the
  problem's detail when present (the fill's reason, which names the `execId`), and the existing
  sentence otherwise. Status, type and title are the same for both; `commandId` is left out of the
  problem's properties when the command had none.
- Kafka is unchanged: the listener acknowledges a repeat already.

### 4. A correlation id when the caller sends none

In `OrderEventAppender`, one private method replaces the three
`command != null ? command.getCorrelationId() : null` expressions:

```java
/** The caller's correlation id, or the order's root order id when it sent none. */
private static String correlationIdOf(Command command, Order order) {
    String sent = command != null ? command.getCorrelationId() : null;
    if (sent != null && !sent.isBlank()) return sent;
    return order.getRootOrderId() != null ? order.getRootOrderId() : order.getOrderId();
}
```

- The default is the value the outbox row already uses as `aggregateId`, and what the contract's
  description of the field says ("the root order this command belongs to").
- For a create the order id is assigned before the event is appended, so the default exists.
- It applies to every command that reaches the appender without a correlation id: REST, Kafka and
  the OMS's own commands.
- A value the caller sent is stored unchanged (AC-7).
- Not changed: the command's own spans read `oms.correlation_id` from the command, so they carry
  it only when the caller sent one. The publish span reads the outbox row and always has it.

### 5. The request templates

`"commandId": "{{$guid}}"` is added to the accept and the fill in
`tools/api-templates/lifecycle.http` and to the fill in `oms-core/rest.http`.

Mapping of the proposal's What Changes: required `commandId` → parts 1 and 2; the create is
exempt → part 2; a repeated `commandId` → unchanged behaviour, now reached by every lifecycle
command over REST; a repeated fill → part 3; the correlation id → part 4; the templates → part 5.

## Contract Changes

`oms-cmd-api.yml`. **BREAKING** for a REST client that sends a command other than a create without
a `commandId`; in this repository only the request templates do.

For each of `OrderAcceptCmd`, `ExecutionCreateCmd`, `OrderRejectCmd`, `OrderCancelCmd`,
`OrderCancelRequestCmd`, `OrderCancelRejectCmd`, `OrderExpireCmd`, `OrderCloseCmd`,
`OrderPlaceCmd`, `OrderReplaceRequestCmd`, `OrderReplaceCmd`, `ExecutionBustCmd`,
`ExecutionWhackCmd` and `ExecutionCorrectCmd`:

```yaml
    OrderAcceptCmd:
      allOf:
        - $ref: '#/components/schemas/Command'
        - type: object
          required:
            - orderId
            - commandId        # new
```

`OrderCreateCmd` and the base `Command` are unchanged. The description of `commandId` on `Command`
gains: "Required on every command except OrderCreateCmd."

The `409` response of `POST /command/execute`:

```yaml
        '409':
          description: >-
            Conflict, as Problem+JSON. Either the order already applied this command, by its
            commandId or, for a fill, by its execId (type urn:oms:error:duplicate-command), or the
            order changed concurrently and the command can be retried (type
            urn:oms:error:concurrent-modification).
```

Avro: none.

## Data & Persistence

None — `order_events.command_id`, `order_events.correlation_id` and `outbox.correlation_id`
exist. No migration. Events written before the change keep a `NULL` correlation id.

## Events & Messaging

None — no topic or schema changes, and the published messages have no correlation id field.
Consumer idempotency on the `commands` topic is unchanged.

## Domain, State & Orchestration

No state or transition changes.

| Request over REST | Before | After |
|---|---|---|
| A command other than a create without `commandId` | dispatched; repeats caught by state only | `400` validation-failed, `errors.commandId` |
| A create without `commandId` | `201` | `201` |
| A repeated `commandId` on an order | `409` duplicate-command | `409` duplicate-command |
| A fill with a stored `(orderId, execId)` and a new `commandId` | `400` | `409` duplicate-command, detail names the `execId` |

## Alternatives & Decisions

- **D1 — A Spring validator on the controller, not a generated annotation.** The generator writes
  no `@NotNull` for a required inherited property. Alternatives: redeclare `commandId` in all 14
  schemas (the generated classes would then shadow the parent's field), or a class-level
  constraint through a vendor extension (hand-written validation code in oms-contracts).
  Rejected: both make the contract or its module carry a workaround. The validator is ten lines
  next to the controller and gives the same answer as bean validation.
- **D2 — The contract still says `required`.** It is what clients and the API Explorer read. A
  test ties the validator to it.
- **D3 — The check is on REST only.** The proposal leaves Kafka out: its header carries the id.
- **D4 — One `409` for both kinds of repeat**, with the detail saying which. A client's retry
  logic then needs one rule: `duplicate-command` means it was applied before.
- **D5 — The default correlation id is set where the event is written.** Alternative: set it on
  the command in the dispatcher. Rejected: the root order id is not known there for a create or
  before the order is loaded.
- **D6 — oms-ui and mission control are not changed.** They send only creates. The proposal
  records what the UI's later cancel and replace actions must do.
- No new dependency and no build change.

## Risks & Mitigations

| Risk | Mitigation |
|---|---|
| A caller outside this repository sends lifecycle commands without an id | The change is marked BREAKING; the answer names the field. No such caller is known |
| A client treats the `409` of a repeated fill as an error where it treated the `400` as one before | Both were non-success answers; the type now says it was applied. Documented in the command API page |
| The generated constructors change | Compile errors point at every caller; builders and setters are not affected |
| The validator and the contract drift | `CommandIdRequiredContractTest` compares them for every command type |
| A sender relies on a `NULL` correlation id | Nothing reads it as a condition; the publish span and the event only gain a value |
| SPEC-0150 and SPEC-0141 change the same controller and dispatcher | Small, separate edits; implemented one after the other in oms-core |

## Test Strategy

| AC | Level (unit / web-mvc / integration / e2e) | Test class#method | What it asserts |
|---|---|---|---|
| AC-1 | web-mvc | `CommandControllerWebMvcTest#aCommandWithoutCommandIdIsRefused` (parameterised over the 14 types) | `400`, `OMS-VAL-002`, `errors` has the key `commandId`; the dispatcher is not called. Also for a blank id |
| AC-1 | integration | `CommandIdRequiredIntegrationTest#aRefusedCancelRequestChangesNothing` | After the `400` the order's `tx_nr` and its number of events are unchanged |
| AC-2 | web-mvc | `CommandControllerWebMvcTest#aCreateWithoutCommandIdIsDispatched` | The create reaches the dispatcher and answers `201` |
| AC-2 | integration | `CommandIdRequiredIntegrationTest#aResentCreateAnswersAsBefore` | A second create with the same `sessionId` and `clOrdId` gets the status and problem type the existing duplicate-order test asserts |
| AC-3 | integration | `CommandIdRequiredIntegrationTest#aCancelRequestRepeatedAfterACancelRejectIsADuplicate` | Cancel request, cancel reject, the same cancel request again: `409` `urn:oms:error:duplicate-command`, no new event |
| AC-4 | integration | `CommandIdRequiredIntegrationTest#twoIdenticalCommandsAtOnceApplyOnce` | Two threads post the same command: one `200`, one `409`, one event with that `command_id` |
| AC-5 | integration | `CommandIdRequiredIntegrationTest#aRepeatedFillAnswers409` | Same `orderId` and `execId`, new `commandId`: `409` duplicate-command, detail contains the `execId`, `cumQty` unchanged |
| AC-5 | unit | `CommandListenerTest` (existing case for a repeated fill) | Still acknowledged on Kafka |
| AC-6 | integration | `CommandIdRequiredIntegrationTest#aCommandWithoutCorrelationIdGetsTheRootOrderId` | For a create and for a fill: the event's `correlation_id` equals the root order id, and so does the outbox row's (read with the relay paused) |
| AC-7 | integration | `CommandIdRequiredIntegrationTest#aSentCorrelationIdIsKept` | The event and the outbox row carry the sent value |
| AC-8 | unit (oms-contracts) | `LifecycleCommandsContractTest#everyCommandButTheCreateRequiresACommandId` | For each type in the discriminator mapping: `required` contains `commandId`, except `OrderCreateCmd` |
| AC-8 | unit | `CommandIdRequiredContractTest#theValidatorAgreesWithTheContract` (oms-core, reads the contract from the oms-contracts jar) | For each type, the validator refuses a missing id exactly when the contract requires it |
| AC-9 | unit | `RequestTemplatesTest#everyTemplateCommandButACreateHasACommandId` (oms-core, reads `../tools/api-templates/*.http` and `rest.http`) | Every JSON body with a `type` other than `OrderCreateCmd` has a `commandId` |
| AC-10 | integration | `CommandIdRequiredIntegrationTest#aCreateAsTheClientsSendItIsApplied` | The body mission control's load generator sends (`type`, `version`, `order`): `201`, and the event has a `correlation_id` |
| (handler) | unit | `GlobalExceptionHandlerTest#aRepeatedFillIsADuplicateCommandProblem` (the class is new unless an earlier ticket has added it) | `409`, the type, the detail from the refusal, no `commandId` property when it is null |

## Policy Compliance

| Policy | Title | Status | How / Justification |
|---|---|---|---|
| P-01 | Contracts live only in oms-contracts | comply | The contract changes in `oms-contracts/src/main/openapi/oms-cmd-api.yml` only |
| P-02 | Specification before code, generated models only | comply | The contract changes first; no model is written by hand |
| P-03 | Never edit generated code | comply | The missing `@NotNull` is not patched into generated code; the rule is a validator in oms-core |
| P-04 | Contracts evolve compatibly | exception | The policy asks that a breaking change is marked BREAKING, lists its consumers and is versioned. The first two are done in the proposal. The API version is not changed: every caller is in this repository and is changed in this ticket, and the proposal defers a version bump until an outside client exists. The breaking change itself is the finding (R-6) |
| P-05 | Every state change is recorded in the event log | comply | Unchanged; the event now always has a correlation id |
| P-06 | Kafka only through the transactional outbox | comply | Unchanged; the outbox row gets the same correlation id |
| P-07 | Schema changes through new Liquibase changesets | n/a | No schema change |
| P-08 | Concurrency and idempotency are explicit | comply | Every lifecycle command over REST now has the id the dedup check and the unique key work on; AC-4 tests the race |
| P-09 | Commands and queries stay separate | comply | Only the command API changes |
| P-10 | State transitions go through the state machine and task pipeline | n/a | No transition changes |
| P-11 | Layering and conventions | comply | A validator in `api` next to the controller; the appender keeps writing the ids |
| P-12 | Jackson 3 only | n/a | No JSON handling added |
| P-13 | Errors and validation follow the framework specs | comply | The existing validation-failed and duplicate-command problems are used |
| P-14 | Test first, every acceptance criterion is proven by an automated test | comply | Every AC has a test above |
| P-15 | Observability | comply | The publish span's `oms.correlation_id` is always set |
| P-16 | Security | n/a | No authorization change; validation runs before authorization as today |
| P-17 | Simplicity and dependencies | comply | One small validator, one private method, no dependency |
| P-18 | Modules build standalone | comply | oms-contracts and oms-core each build on their own |
| P-19 | Documentation follows behaviour | comply | The pages below are updated |

## Knowledge Base Updates

- `oms-knowledge-base/domain/interfaces/command-api.md` — `commandId` required except on a
  create; the `409` for a repeated fill; the default correlation id.
- `oms-knowledge-base/architecture/patterns/` — the idempotency sections of the Kafka and the
  transaction pattern pages: REST commands are deduplicated by `commandId` like Kafka commands.
- `oms-knowledge-base/domain/model/order-event.md` — `correlation_id` is always set for new
  events.
- `oms-knowledge-base/architecture/assessments/architecture-review-2026-12-16.md` and `log.md` —
  R-6 closed.
- `tools/api-templates/lifecycle.http`, `oms-core/rest.http` — the ids.
